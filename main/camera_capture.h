#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "camera_tuning.h"
#include "esp_err.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    uint32_t power_ms;
    uint32_t init_ms;
    uint32_t total_ms;
    bool used_stock_fallback;
    bool binned_xga;
} camera_capture_timing_t;

typedef struct {
    uint8_t *data;
    size_t size;
    uint16_t width;
    uint16_t height;
    camera_photo_settings_t settings;
    camera_capture_timing_t timing;
} camera_owned_jpeg_t;

/*
 * Capture one production-candidate JPEG into owned PSRAM.
 *
 * On every return path the ESP camera frame is returned, the driver is
 * deinitialized, and GPIO42/U9 is disabled. The caller owns result->data only
 * after ESP_OK and must release it with camera_capture_release().
 */
esp_err_t camera_capture_qxga_owned(camera_owned_jpeg_t *result);
esp_err_t camera_capture_qxga_owned_timeout(camera_owned_jpeg_t *result, int timeout_ms);
/*
 * As above with the given settings, which the caller has validated
 * (camera_tuning_logic.hpp); NULL means CAMERA_TUNING_BASELINE.
 */
esp_err_t camera_capture_qxga_owned_tuned(camera_owned_jpeg_t *result,
                                          const camera_tuning_t *tuning,
                                          int timeout_ms);
esp_err_t camera_capture_qxga_owned_with_mode(camera_owned_jpeg_t *result,
                                              const camera_tuning_t *tuning,
                                              int timeout_ms,
                                              bool use_fast_init);
void camera_capture_release(camera_owned_jpeg_t *result);

#ifdef __cplusplus
}
#endif
