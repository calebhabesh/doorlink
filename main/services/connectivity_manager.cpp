#include "services/connectivity_manager.hpp"

#include "camera_tuning_logic.hpp"
#include "config.h"
#include "controller_logic.hpp"
#include "esp_log.h"
#include "esp_timer.h"
#include "wifi_bringup.h"

namespace doorbell {
namespace {
constexpr const char *kTag = "ConnectivityManager";
constexpr std::size_t kCameraSettingsMaxBytes = 256;
}

ConnectivityManager::~ConnectivityManager()
{
    (void)shutdown();
}

esp_err_t ConnectivityManager::connect(int timeout_ms)
{
    if (connected_.load()) {
        return ESP_OK;
    }

    const esp_err_t err = wifi_bringup_connect_bounded_timeout(timeout_ms);
    connected_.store(err == ESP_OK);
    if (!connected_.load()) {
        ESP_LOGE(kTag, "Wi-Fi connection failed: %s", esp_err_to_name(err));
    }
    return err;
}

wifi_connect_telemetry_t ConnectivityManager::last_connect_telemetry() const
{
    wifi_connect_telemetry_t telemetry{};
    (void)wifi_bringup_get_connect_telemetry(&telemetry);
    return telemetry;
}

esp_err_t ConnectivityManager::trigger(const char *event_id,
                                       const char *event_type,
                                       const char *device_id,
                                       const char *firmware_version,
                                       bool dispatch_alerts,
                                       int timeout_ms,
                                       const doorbell_telemetry_t *telemetry) const
{
    if (!connected_.load()) {
        return ESP_ERR_INVALID_STATE;
    }
    return wifi_bringup_trigger_event_with_telemetry_timeout(
        event_id, event_type, device_id, firmware_version,
        battery_millivolts_.load(), session_ends_in_ms(), dispatch_alerts,
        telemetry, timeout_ms);
}

std::uint32_t ConnectivityManager::session_ends_in_ms() const
{
    return static_cast<std::uint32_t>(
        remaining_ms_until(session_end_us_.load(), esp_timer_get_time()));
}

esp_err_t ConnectivityManager::report_session_end(const char *session_id,
                                                  int timeout_ms) const
{
    if (!connected_.load()) return ESP_ERR_INVALID_STATE;
    const std::uint32_t ends_in_ms = session_ends_in_ms();
    if (ends_in_ms == 0) return ESP_ERR_INVALID_STATE;
    return wifi_bringup_report_session_end(session_id, ends_in_ms, timeout_ms);
}

esp_err_t ConnectivityManager::upload(const CapturedImage *image,
                                      const RecordedAudio *audio,
                                      const char *event_type,
                                      const char *event_id,
                                      const char *device_id,
                                      const char *firmware_version,
                                      int timeout_ms) const
{
    if (!connected_.load() || !event_type ||
        ((!image || !image->valid()) && (!audio || !audio->valid()))) {
        return ESP_ERR_INVALID_STATE;
    }
    return wifi_bringup_upload_event_timeout(
        image && image->valid() ? image->data() : nullptr,
        image && image->valid() ? image->size() : 0,
        audio && audio->valid() ? audio->data() : nullptr,
        audio && audio->valid() ? audio->size() : 0, event_type, event_id,
        device_id, firmware_version, battery_millivolts_.load(),
        image && image->valid() ? &image->settings() : nullptr, timeout_ms);
}

esp_err_t ConnectivityManager::fetch_camera_tuning(camera_tuning_t &tuning,
                                                   const char *device_id,
                                                   std::uint32_t running_version,
                                                   int timeout_ms) const
{
    if (!connected_.load()) return ESP_ERR_INVALID_STATE;
    char url[256];
    if (!camera_tuning::settings_url(GATEWAY_API_URL, running_version, device_id,
                                     url, sizeof(url))) {
        return ESP_ERR_INVALID_ARG;
    }
    char body[kCameraSettingsMaxBytes];
    std::size_t length = 0;
    const esp_err_t err = wifi_bringup_get_gateway_body(
        url, body, sizeof(body), &length, timeout_ms);
    if (err != ESP_OK) return err;
    camera_tuning_t parsed{};
    if (!camera_tuning::parse_settings(body, length, parsed)) {
        ESP_LOGW(kTag, "Gateway camera settings were not valid: %.*s",
                 static_cast<int>(length), body);
        return ESP_ERR_INVALID_RESPONSE;
    }
    tuning = parsed;
    return ESP_OK;
}

esp_err_t ConnectivityManager::shutdown()
{
    if (!connected_.load()) {
        return ESP_OK;
    }
    const esp_err_t err = wifi_bringup_stop_bounded();
    connected_.store(false);
    return err;
}

esp_err_t ConnectivityManager::close_session(const char *session_id,
                                              int timeout_ms) const
{
    if (!connected_.load()) return ESP_ERR_INVALID_STATE;
    return wifi_bringup_close_session(session_id, timeout_ms);
}

esp_err_t ConnectivityManager::complete_press(const char *press_id,
                                               std::uint32_t duration_ms,
                                               int timeout_ms) const
{
    if (!connected_.load()) return ESP_ERR_INVALID_STATE;
    return wifi_bringup_complete_press(press_id, duration_ms, timeout_ms);
}

}  // namespace doorbell
