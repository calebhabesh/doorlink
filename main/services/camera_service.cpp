#include "services/camera_service.hpp"

#include "camera_tuning_logic.hpp"
#include "esp_attr.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "nvs.h"
#include "nvs_flash.h"

namespace doorbell {
namespace {
constexpr const char *kTag = "CameraService";
constexpr const char *kNvsNamespace = "camera";
constexpr const char *kNvsKey = "tuning";
constexpr std::uint32_t kRtcCacheMagic = 0x43414d31;  // "CAM1"

// A copy of the stored settings that survives deep sleep, so a press does not
// wait for NVS before its photo. Any reset clears it and NVS is read instead.
RTC_DATA_ATTR std::uint32_t s_cache_magic = 0;
RTC_DATA_ATTR camera_tuning_t s_cache{};

void remember(const camera_tuning_t &tuning)
{
    s_cache = tuning;
    s_cache_magic = kRtcCacheMagic;
}

/**
 * The first press after a reset reads NVS before Wi-Fi has started. NVS is
 * initialized here if needed; a partition that needs erasing is left for the
 * Wi-Fi code to repair, and the photo uses the baseline.
 */
esp_err_t read_nvs(camera_tuning_t &out)
{
    esp_err_t err = nvs_flash_init();
    if (err != ESP_OK) return err;
    nvs_handle_t handle = 0;
    err = nvs_open(kNvsNamespace, NVS_READONLY, &handle);
    if (err != ESP_OK) return err;
    std::uint8_t blob[camera_tuning::kBlobBytes]{};
    std::size_t length = sizeof(blob);
    err = nvs_get_blob(handle, kNvsKey, blob, &length);
    nvs_close(handle);
    if (err != ESP_OK) return err;
    return camera_tuning::decode(blob, length, out) ? ESP_OK
                                                    : ESP_ERR_INVALID_STATE;
}

camera_tuning_t current_tuning()
{
    if (s_cache_magic == kRtcCacheMagic && camera_tuning::valid(s_cache)) {
        return s_cache;
    }
    const std::int64_t started_us = esp_timer_get_time();
    camera_tuning_t stored{};
    const esp_err_t err = read_nvs(stored);
    const camera_tuning_t tuning =
        camera_tuning::effective(err == ESP_OK ? &stored : nullptr);
    if (err != ESP_OK && err != ESP_ERR_NVS_NOT_FOUND) {
        ESP_LOGW(kTag, "Stored camera settings unusable (%s); using the baseline",
                 esp_err_to_name(err));
    }
    ESP_LOGI(kTag, "Camera settings read from NVS in %.1f ms: profile %u",
             static_cast<double>(esp_timer_get_time() - started_us) / 1000.0,
             static_cast<unsigned>(tuning.profile));
    remember(tuning);
    return tuning;
}
}  // namespace

CapturedImage::~CapturedImage()
{
    reset();
}

void CapturedImage::reset()
{
    camera_capture_release(&image_);
}

esp_err_t CameraService::capture(CapturedImage &image, int timeout_ms) const
{
    image.reset();
    const camera_tuning_t tuning = current_tuning();
    const esp_err_t err =
        camera_capture_qxga_owned_tuned(&image.image_, &tuning, timeout_ms);
    if (err != ESP_OK) {
        ESP_LOGE(kTag, "QXGA capture failed: %s", esp_err_to_name(err));
    }
    return err;
}

esp_err_t CameraService::store_tuning(const camera_tuning_t &tuning) const
{
    if (!camera_tuning::valid(tuning)) return ESP_ERR_INVALID_ARG;
    const camera_tuning_t current = current_tuning();
    if (camera_tuning::same(current, tuning)) return ESP_OK;

    esp_err_t err = nvs_flash_init();
    nvs_handle_t handle = 0;
    if (err == ESP_OK) err = nvs_open(kNvsNamespace, NVS_READWRITE, &handle);
    if (err != ESP_OK) {
        ESP_LOGW(kTag, "Could not open NVS for camera settings: %s",
                 esp_err_to_name(err));
        return err;
    }
    std::uint8_t blob[camera_tuning::kBlobBytes];
    camera_tuning::encode(tuning, blob);
    err = nvs_set_blob(handle, kNvsKey, blob, sizeof(blob));
    if (err == ESP_OK) err = nvs_commit(handle);
    nvs_close(handle);
    if (err != ESP_OK) {
        ESP_LOGW(kTag, "Could not store camera settings: %s", esp_err_to_name(err));
        return err;
    }
    remember(tuning);
    ESP_LOGI(kTag,
             "Next photo uses profile %u (gain_ceiling=0x%03x max_exposure=%u jpeg_quality=%u)",
             static_cast<unsigned>(tuning.profile),
             static_cast<unsigned>(tuning.gain_ceiling),
             static_cast<unsigned>(tuning.max_exposure_lines),
             static_cast<unsigned>(tuning.jpeg_quality));
    return ESP_OK;
}

}  // namespace doorbell
