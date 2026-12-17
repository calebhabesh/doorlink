#include "services/ota_service.hpp"

#include <algorithm>
#include <cctype>
#include <cinttypes>
#include <climits>
#include <cstdio>
#include <cstring>

#include "camera_power.h"
#include "config.h"
#include "esp_app_desc.h"
#include "esp_attr.h"
#include "esp_http_client.h"
#include "esp_log.h"
#include "esp_ota_ops.h"
#include "esp_partition.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "ota_logic.hpp"
#include "sdkconfig.h"

#ifndef DEVICE_ID
#define DEVICE_ID "smart-doorbell"
#endif

namespace doorbell {
namespace {
constexpr const char *kTag = "OtaService";
constexpr int kManifestTimeoutMs = 5000;
constexpr int kReportTimeoutMs = 5000;
constexpr int kSelfTestWifiTimeoutMs = 20000;
constexpr int kSelfTestReportAttempts = 3;
/** Wall-clock budget for erasing, downloading, and verifying one image. */
constexpr std::int64_t kInstallBudgetUs = 120LL * 1000 * 1000;
/** Longest a single read may wait for data before the download fails. */
constexpr int kReadStallMs = 10000;
constexpr std::size_t kManifestMaxBytes = 512;
constexpr std::size_t kDownloadChunkBytes = 4096;

#ifdef CONFIG_SMART_DOORBELL_OTA_TEST_FAIL_SELF_TEST
constexpr bool kForceSelfTestFailure = true;
#else
constexpr bool kForceSelfTestFailure = false;
#endif

// Failed attempts at one offered version. RTC memory survives deep sleep but is
// cleared by any reset; see ota::kMaxInstallAttempts.
RTC_DATA_ATTR std::uint32_t s_failed_offer_version = 0;
RTC_DATA_ATTR std::uint32_t s_failed_offer_attempts = 0;

std::uint32_t running_version()
{
    return ota::parse_version(esp_app_get_description()->version);
}

int remaining_ms(std::int64_t deadline_us)
{
    const std::int64_t left_us = deadline_us - esp_timer_get_time();
    if (left_us <= 0) return 0;
    return static_cast<int>(std::min<std::int64_t>((left_us + 999) / 1000, INT_MAX));
}

bool device_id_is_url_safe()
{
    const char *id = DEVICE_ID;
    if (*id == '\0') return false;
    for (; *id != '\0'; ++id) {
        const unsigned char value = static_cast<unsigned char>(*id);
        if (!std::isalnum(value) && value != '-' && value != '_' && value != '.') {
            return false;
        }
    }
    return true;
}

/** Owns one esp_http_client request to the gateway. */
class GatewayRequest final {
public:
    GatewayRequest(const char *url, esp_http_client_method_t method,
                   int timeout_ms, int buffer_size = 1024)
    {
        esp_http_client_config_t config{};
        config.url = url;
        config.method = method;
        config.timeout_ms = timeout_ms;
        config.disable_auto_redirect = true;
        config.buffer_size = buffer_size;
        client_ = esp_http_client_init(&config);
#ifdef GATEWAY_API_KEY
        if (client_ != nullptr) {
            esp_http_client_set_header(client_, "X-API-Key", GATEWAY_API_KEY);
        }
#endif
    }

    ~GatewayRequest()
    {
        if (client_ != nullptr) {
            esp_http_client_close(client_);
            esp_http_client_cleanup(client_);
        }
    }

    GatewayRequest(const GatewayRequest &) = delete;
    GatewayRequest &operator=(const GatewayRequest &) = delete;

    esp_http_client_handle_t handle() const { return client_; }

    /** Sends a bodiless request and reads the response headers. */
    esp_err_t open_without_body(int &status, std::int64_t &content_length)
    {
        if (client_ == nullptr) return ESP_ERR_NO_MEM;
        esp_err_t err = esp_http_client_open(client_, 0);
        if (err != ESP_OK) return err;
        content_length = esp_http_client_fetch_headers(client_);
        if (content_length < 0) return ESP_FAIL;
        status = esp_http_client_get_status_code(client_);
        return ESP_OK;
    }

private:
    esp_http_client_handle_t client_{nullptr};
};

/**
 * Asks the gateway what it offers. The query tells it what this device runs
 * and which version it rolled back, for System Health. A 204 means nothing is
 * offered and leaves `offered` at version 0.
 */
esp_err_t fetch_manifest(std::uint32_t running, std::uint32_t rolled_back,
                         ota::Manifest &offered)
{
    char url[256];
    if (!ota::firmware_url(GATEWAY_API_URL, "/manifest", url, sizeof(url))) {
        return ESP_ERR_INVALID_ARG;
    }
    const std::size_t base_length = std::strlen(url);
    const bool include_id = device_id_is_url_safe();
    const int query_length = std::snprintf(
        url + base_length, sizeof(url) - base_length,
        "?running=%" PRIu32 "&rolledBack=%" PRIu32 "%s%s", running, rolled_back,
        include_id ? "&deviceId=" : "", include_id ? DEVICE_ID : "");
    if (query_length < 0 ||
        static_cast<std::size_t>(query_length) >= sizeof(url) - base_length) {
        return ESP_ERR_INVALID_SIZE;
    }

    const std::int64_t deadline_us =
        esp_timer_get_time() + static_cast<std::int64_t>(kManifestTimeoutMs) * 1000;
    GatewayRequest request(url, HTTP_METHOD_GET, kManifestTimeoutMs);
    int status = 0;
    std::int64_t content_length = 0;
    esp_err_t err = request.open_without_body(status, content_length);
    if (err != ESP_OK) return err;
    if (status == 204) {
        offered = ota::Manifest{};
        return ESP_OK;
    }
    if (status != 200) {
        ESP_LOGW(kTag, "Manifest request returned HTTP %d", status);
        return ESP_FAIL;
    }
    if (content_length > static_cast<std::int64_t>(kManifestMaxBytes)) {
        return ESP_ERR_INVALID_SIZE;
    }

    // Spring may send JSON chunked, so read until the body is complete rather
    // than trusting content_length.
    char body[kManifestMaxBytes];
    std::size_t used = 0;
    while (true) {
        const int left_ms = remaining_ms(deadline_us);
        if (left_ms == 0) return ESP_ERR_TIMEOUT;
        if (used == sizeof(body)) {
            if (!esp_http_client_is_complete_data_received(request.handle())) {
                return ESP_ERR_INVALID_SIZE;
            }
            break;
        }
        esp_http_client_set_timeout_ms(request.handle(), left_ms);
        const int read = esp_http_client_read(
            request.handle(), body + used, static_cast<int>(sizeof(body) - used));
        if (read == -ESP_ERR_HTTP_EAGAIN) continue;
        if (read < 0) return ESP_FAIL;
        if (read == 0) break;
        used += static_cast<std::size_t>(read);
    }

    ota::Manifest parsed{};
    if (!ota::parse_manifest(body, used, parsed)) return ESP_ERR_INVALID_RESPONSE;
    offered = parsed;
    return ESP_OK;
}

/**
 * Tells the gateway how an update went. Best effort except during the
 * self-test, where the gateway's acknowledgement is part of the test.
 */
esp_err_t post_report(const char *result, std::uint32_t offered_version,
                      const char *detail)
{
    char url[192];
    if (!ota::firmware_url(GATEWAY_API_URL, "/report", url, sizeof(url))) {
        return ESP_ERR_INVALID_ARG;
    }
    char body[256];
    const int body_length = std::snprintf(
        body, sizeof(body),
        "{\"deviceId\":\"%s\",\"runningVersion\":\"%s\",\"offeredVersion\":%" PRIu32
        ",\"result\":\"%s\",\"detail\":\"%s\"}",
        DEVICE_ID, esp_app_get_description()->version, offered_version, result,
        detail != nullptr ? detail : "");
    if (body_length < 0 || static_cast<std::size_t>(body_length) >= sizeof(body)) {
        return ESP_ERR_INVALID_SIZE;
    }

    GatewayRequest request(url, HTTP_METHOD_POST, kReportTimeoutMs);
    if (request.handle() == nullptr) return ESP_ERR_NO_MEM;
    esp_http_client_set_header(request.handle(), "Content-Type", "application/json");
    esp_err_t err = esp_http_client_open(request.handle(), body_length);
    if (err != ESP_OK) return err;
    if (esp_http_client_write(request.handle(), body, body_length) != body_length) {
        return ESP_FAIL;
    }
    if (esp_http_client_fetch_headers(request.handle()) < 0) return ESP_FAIL;
    const int status = esp_http_client_get_status_code(request.handle());
    if (status < 200 || status >= 300) {
        ESP_LOGW(kTag, "Update report '%s' returned HTTP %d", result, status);
        return ESP_FAIL;
    }
    return ESP_OK;
}

/** The version in the slot this device last rolled back from, or 0. */
std::uint32_t rolled_back_version()
{
    const esp_partition_t *invalid = esp_ota_get_last_invalid_partition();
    if (invalid == nullptr) return 0;
    esp_app_desc_t description{};
    if (esp_ota_get_partition_description(invalid, &description) != ESP_OK) {
        return 0;
    }
    return ota::parse_version(description.version);
}

/**
 * Streams the offered image into `target`. esp_ota_end() checks the image's
 * SHA-256 and, with CONFIG_SECURE_SIGNED_ON_UPDATE_NO_SECURE_BOOT, its RSA
 * signature against the running app's key before it can be selected for boot.
 */
esp_err_t download_and_install(const ota::Manifest &offer,
                               const esp_partition_t *target,
                               const char *&failure)
{
    const std::int64_t deadline_us = esp_timer_get_time() + kInstallBudgetUs;
    char path[32];
    std::snprintf(path, sizeof(path), "/images/%" PRIu32, offer.version);
    char url[192];
    if (!ota::firmware_url(GATEWAY_API_URL, path, url, sizeof(url))) {
        failure = "bad_url";
        return ESP_ERR_INVALID_ARG;
    }

    // Erase before connecting, so the gateway's response does not sit unread
    // for the seconds an erase of about 2 MB takes.
    esp_ota_handle_t handle = 0;
    esp_err_t err = esp_ota_begin(target, offer.size, &handle);
    if (err != ESP_OK) {
        failure = "begin_failed";
        return err;
    }
    auto fail = [&](const char *why, esp_err_t code) -> esp_err_t {
        failure = why;
        (void)esp_ota_abort(handle);
        return code;
    };

    int left_ms = remaining_ms(deadline_us);
    if (left_ms == 0) return fail("timeout", ESP_ERR_TIMEOUT);
    GatewayRequest request(url, HTTP_METHOD_GET, std::min(kReadStallMs, left_ms),
                           static_cast<int>(kDownloadChunkBytes));
    int status = 0;
    std::int64_t content_length = 0;
    err = request.open_without_body(status, content_length);
    if (err != ESP_OK) return fail("connect_failed", err);
    if (status != 200) {
        ESP_LOGW(kTag, "Image request returned HTTP %d", status);
        return fail("http_status", ESP_FAIL);
    }
    if (content_length != static_cast<std::int64_t>(offer.size)) {
        return fail("size_mismatch", ESP_ERR_INVALID_SIZE);
    }

    // Static so the 4 KB buffer stays off the controller task's stack.
    static std::uint8_t buffer[kDownloadChunkBytes];
    std::uint8_t prefix[ota::kImageVersionPrefixBytes];
    std::size_t prefix_used = 0;
    bool version_checked = false;
    std::uint32_t received = 0;
    while (received < offer.size) {
        left_ms = remaining_ms(deadline_us);
        if (left_ms == 0) return fail("timeout", ESP_ERR_TIMEOUT);
        esp_http_client_set_timeout_ms(request.handle(), std::min(kReadStallMs, left_ms));
        const int wanted = static_cast<int>(
            std::min<std::uint32_t>(kDownloadChunkBytes, offer.size - received));
        const int read = esp_http_client_read(
            request.handle(), reinterpret_cast<char *>(buffer), wanted);
        if (read == -ESP_ERR_HTTP_EAGAIN) continue;
        if (read <= 0) return fail("read_failed", ESP_FAIL);

        if (!version_checked) {
            const std::size_t take = std::min<std::size_t>(
                sizeof(prefix) - prefix_used, static_cast<std::size_t>(read));
            std::memcpy(prefix + prefix_used, buffer, take);
            prefix_used += take;
            if (prefix_used == sizeof(prefix)) {
                std::uint32_t image_version = 0;
                if (!ota::image_version(prefix, sizeof(prefix), image_version) ||
                    image_version != offer.version) {
                    return fail("image_version_mismatch", ESP_ERR_INVALID_VERSION);
                }
                version_checked = true;
            }
        }
        err = esp_ota_write(handle, buffer, static_cast<std::size_t>(read));
        if (err != ESP_OK) return fail("write_failed", err);
        received += static_cast<std::uint32_t>(read);
    }
    if (!version_checked) return fail("image_too_small", ESP_ERR_INVALID_SIZE);

    // esp_ota_end() releases the handle whatever it returns.
    err = esp_ota_end(handle);
    if (err != ESP_OK) {
        failure = err == ESP_ERR_OTA_VALIDATE_FAILED ? "verify_failed" : "end_failed";
        return err;
    }
    esp_app_desc_t description{};
    err = esp_ota_get_partition_description(target, &description);
    if (err != ESP_OK || ota::parse_version(description.version) != offer.version) {
        failure = "installed_version_mismatch";
        return err != ESP_OK ? err : ESP_ERR_INVALID_VERSION;
    }
    err = esp_ota_set_boot_partition(target);
    if (err != ESP_OK) {
        failure = "set_boot_failed";
        return err;
    }
    return ESP_OK;
}

/**
 * Marks the running image invalid and reboots into the previous one. That only
 * returns when no other image can boot; keeping this one then beats sleeping
 * in PENDING_VERIFY.
 */
void roll_back_or_keep()
{
    const esp_err_t err = esp_ota_mark_app_invalid_rollback_and_reboot();
    ESP_LOGE(kTag, "Rollback impossible (%s); keeping the running image",
             esp_err_to_name(err));
    (void)esp_ota_mark_app_valid_cancel_rollback();
}

}  // namespace

bool OtaService::running_image_pending() const
{
    const esp_partition_t *running = esp_ota_get_running_partition();
    esp_ota_img_states_t state = ESP_OTA_IMG_UNDEFINED;
    return running != nullptr &&
           esp_ota_get_state_partition(running, &state) == ESP_OK &&
           state == ESP_OTA_IMG_PENDING_VERIFY;
}

void OtaService::confirm_or_roll_back(CameraService &camera,
                                      ConnectivityManager &connectivity) const
{
    const char *version = esp_app_get_description()->version;
    ESP_LOGW(kTag, "Version %s is installed but unconfirmed; running its self-test",
             version);

    // Step 1 (PWR-01: RF guaranteed off): verify a 1-frame camera capture and
    // confirm camera rails power down cleanly before enabling Wi-Fi.
    CapturedImage test_image;
    const esp_err_t cam_err = camera.capture(test_image, 4000);
    const bool image_valid = test_image.valid();
    const camera_capture_timing_t cam_timing = test_image.timing();
    test_image.reset();

    bool cam_power_stuck = camera_power_is_enabled();
    if (cam_power_stuck) {
        ESP_LOGE(kTag, "Camera power remained enabled after OTA self-test capture; disabling");
        (void)camera_power_disable();
    }

    if (cam_err != ESP_OK || !image_valid || cam_power_stuck) {
        ESP_LOGE(kTag,
                 "OTA camera self-test failed (err=%s valid=%d cam_pwr=%d); rolling back without enabling Wi-Fi",
                 esp_err_to_name(cam_err), image_valid ? 1 : 0,
                 cam_power_stuck ? 1 : 0);
        roll_back_or_keep();
        return;
    }

    char detail[64];
    const int detail_len = std::snprintf(
        detail, sizeof(detail), "self_test_passed:%s_%" PRIu32 "ms",
        cam_timing.used_stock_fallback ? "cam_fallback" : "cam_fast",
        cam_timing.total_ms);
    const char *report_detail =
        (detail_len > 0 && static_cast<std::size_t>(detail_len) < sizeof(detail))
            ? detail
            : "self_test_passed";

    // Step 2 (Camera off): join Wi-Fi and require gateway acknowledgement.
    bool acknowledged = false;
    const esp_err_t wifi_err = connectivity.connect(kSelfTestWifiTimeoutMs);
    if (wifi_err == ESP_OK && !kForceSelfTestFailure) {
        for (int attempt = 1; attempt <= kSelfTestReportAttempts && !acknowledged;
             ++attempt) {
            acknowledged =
                post_report("installed", running_version(), report_detail) == ESP_OK;
            if (!acknowledged && attempt < kSelfTestReportAttempts) {
                vTaskDelay(pdMS_TO_TICKS(1000));
            }
        }
    }

    if (acknowledged) {
        const esp_err_t err = esp_ota_mark_app_valid_cancel_rollback();
        if (err == ESP_OK) {
            ESP_LOGI(kTag, "Self-test passed (%s); version %s confirmed",
                     report_detail, version);
            return;
        }
        ESP_LOGE(kTag, "Could not confirm version %s: %s", version,
                 esp_err_to_name(err));
    } else if (kForceSelfTestFailure && wifi_err == ESP_OK) {
        ESP_LOGE(kTag, "Self-test failure forced by a bench-test build; rolling back");
        (void)post_report("rolled_back", running_version(), "self_test_forced_failure");
    } else {
        ESP_LOGE(kTag, "Self-test failed (Wi-Fi: %s; gateway did not acknowledge); "
                 "rolling back", esp_err_to_name(wifi_err));
    }
    (void)connectivity.shutdown();
    roll_back_or_keep();
}

void OtaService::refuse_sleep_while_pending() const
{
    if (!running_image_pending()) return;
    ESP_LOGE(kTag, "Refusing to deep-sleep on an unconfirmed image; rolling back");
    roll_back_or_keep();
}

OtaService::CheckResult OtaService::check_and_install(
    const ConnectivityManager &connectivity) const
{
    if (!connectivity.connected() || running_image_pending()) {
        return CheckResult::NoUpdate;
    }
    const std::uint32_t running = running_version();
    const std::uint32_t rolled_back = rolled_back_version();

    ota::Manifest offer{};
    esp_err_t err = fetch_manifest(running, rolled_back, offer);
    if (err != ESP_OK) {
        ESP_LOGW(kTag, "Update check failed: %s", esp_err_to_name(err));
        return CheckResult::NoUpdate;
    }
    if (offer.version != s_failed_offer_version) {
        s_failed_offer_version = offer.version;
        s_failed_offer_attempts = 0;
    }

    const esp_partition_t *target = esp_ota_get_next_update_partition(nullptr);
    const std::uint32_t battery_mv = connectivity.battery_millivolts();
    const ota::UpdateDecision decision = ota::decide_update(
        running, offer, rolled_back, s_failed_offer_attempts, battery_mv,
        target != nullptr ? target->size : 0);
    ESP_LOGI(kTag,
             "Update check: running=%" PRIu32 " offered=%" PRIu32
             " rolled_back=%" PRIu32 " battery=%" PRIu32 " mV -> %s",
             running, offer.version, rolled_back, battery_mv,
             ota::decision_name(decision));
    if (decision != ota::UpdateDecision::Install) return CheckResult::NoUpdate;

    const std::int64_t started_us = esp_timer_get_time();
    const char *failure = "unknown";
    ESP_LOGI(kTag, "Installing version %" PRIu32 " (%" PRIu32 " bytes) into %s",
             offer.version, offer.size, target->label);
    err = download_and_install(offer, target, failure);
    const double seconds =
        static_cast<double>(esp_timer_get_time() - started_us) / 1e6;
    if (err == ESP_OK) {
        ESP_LOGW(kTag, "Version %" PRIu32 " verified and set to boot after %.1f s",
                 offer.version, seconds);
        return CheckResult::Installed;
    }

    ++s_failed_offer_attempts;
    ESP_LOGE(kTag, "Update to %" PRIu32 " failed after %.1f s (%s): %s",
             offer.version, seconds, failure, esp_err_to_name(err));
    (void)post_report("failed", offer.version, failure);
    return CheckResult::Failed;
}

}  // namespace doorbell
