#include "camera_capture.h"

#include <stdbool.h>
#include <string.h>

#include "board_pins.h"
#include "camera_power.h"
#include "esp_camera.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "ov5640_mode_fix.h"

static const char *TAG = "camera_capture";

#ifndef CAMERA_XCLK_HZ
#define CAMERA_XCLK_HZ 10000000
#endif
#define CAMERA_MAINS_HZ 60

/*
 * Gain ceiling, exposure cap, and JPEG quality come from camera_tuning_t:
 * the gateway's choice when one is stored, otherwise CAMERA_TUNING_BASELINE
 * (2.0x gain, no exposure cap, quality 12), which firmware 6 used for every
 * photo. The 2.0x cap kept the OV5640's column stripes down, at the cost of
 * up to ~220 ms exposures and motion blur in dim light; the gateway now
 * removes stripes and grain, so profiles trade gain for shorter exposures.
 */

#ifndef CONFIG_SMART_DOORBELL_CAMERA_CONVERGENCE_FRAMES
#define CONFIG_SMART_DOORBELL_CAMERA_CONVERGENCE_FRAMES 0
#endif

#ifndef CAMERA_DENOISE_LEVEL
#define CAMERA_DENOISE_LEVEL 0
#endif

static bool jpeg_has_markers(const camera_fb_t *frame)
{
    return frame && frame->buf && frame->len >= 4 &&
           frame->buf[0] == 0xff && frame->buf[1] == 0xd8 &&
           frame->buf[frame->len - 2] == 0xff &&
           frame->buf[frame->len - 1] == 0xd9;
}

/* Current AEC exposure (whole lines) and gain (16 = 1.0x) from the sensor. */
static bool read_aec_state(sensor_t *sensor, uint16_t *exposure_lines,
                           uint16_t *gain_x16)
{
    int r3500 = sensor->get_reg(sensor, 0x3500, 0xff);
    int r3501 = sensor->get_reg(sensor, 0x3501, 0xff);
    int r3502 = sensor->get_reg(sensor, 0x3502, 0xff);
    int r350a = sensor->get_reg(sensor, 0x350a, 0xff);
    int r350b = sensor->get_reg(sensor, 0x350b, 0xff);
    if (r3500 < 0 || r3501 < 0 || r3502 < 0 || r350a < 0 || r350b < 0) {
        return false;
    }
    /* 0x3500-0x3502 hold the exposure with 4 fractional bits. */
    uint32_t exposure = ((uint32_t)(r3500 & 0x0f) << 12) |
                        ((uint32_t)r3501 << 4) | ((uint32_t)(r3502 & 0xf0) >> 4);
    *exposure_lines = exposure > UINT16_MAX ? UINT16_MAX : (uint16_t)exposure;
    *gain_x16 = (uint16_t)(((r350a & 0x03) << 8) | r350b);
    return true;
}

/* Live white-balance gains. All zero if any register could not be read. */
static camera_awb_gains_t read_awb_gains(sensor_t *sensor)
{
    uint16_t gains[3] = {0};
    for (int i = 0; i < 3; ++i) {
        const int high = sensor->get_reg(sensor, 0x3400 + 2 * i, 0xff);
        const int low = sensor->get_reg(sensor, 0x3401 + 2 * i, 0xff);
        if (high < 0 || low < 0) {
            return (camera_awb_gains_t) {0};
        }
        gains[i] = (uint16_t)(((high & 0x0f) << 8) | low);
    }
    return (camera_awb_gains_t) {
        .red = gains[0], .green = gains[1], .blue = gains[2]};
}

#if CONFIG_LOG_DEFAULT_LEVEL >= ESP_LOG_DEBUG
static void log_sensor_diag(sensor_t *sensor, const char *stage, unsigned frame_idx, int64_t capture_started_us)
{
    if (!sensor) return;

    int r3500 = sensor->get_reg(sensor, 0x3500, 0xff);
    int r3501 = sensor->get_reg(sensor, 0x3501, 0xff);
    int r3502 = sensor->get_reg(sensor, 0x3502, 0xff);
    int r350a = sensor->get_reg(sensor, 0x350a, 0xff);
    int r350b = sensor->get_reg(sensor, 0x350b, 0xff);
    int r380c = sensor->get_reg(sensor, 0x380c, 0xff);
    int r380d = sensor->get_reg(sensor, 0x380d, 0xff);
    int r380e = sensor->get_reg(sensor, 0x380e, 0xff);
    int r380f = sensor->get_reg(sensor, 0x380f, 0xff);

    if (r3500 < 0 || r3501 < 0 || r3502 < 0 || r350a < 0 || r350b < 0 ||
        r380c < 0 || r380d < 0 || r380e < 0 || r380f < 0) {
        ESP_LOGE(TAG, "[AEC_DIAG] Failed to read sensor registers at stage '%s'", stage);
        return;
    }

    int r3a02 = sensor->get_reg(sensor, 0x3a02, 0xff);
    int r3a03 = sensor->get_reg(sensor, 0x3a03, 0xff);
    int r3a18 = sensor->get_reg(sensor, 0x3a18, 0xff);
    int r3a19 = sensor->get_reg(sensor, 0x3a19, 0xff);

    uint32_t exp_raw = ((uint32_t)(r3500 & 0x0f) << 12) | ((uint32_t)r3501 << 4) | ((uint32_t)(r3502 & 0xf0) >> 4);
    uint16_t gain_raw = ((uint16_t)(r350a & 0x03) << 8) | (uint16_t)r350b;
    float gain_x = (float)gain_raw / 16.0f;
    uint16_t hts = ((uint16_t)r380c << 8) | (uint16_t)r380d;
    uint16_t vts = ((uint16_t)r380e << 8) | (uint16_t)r380f;
    uint16_t aec_max = ((uint16_t)r3a02 << 8) | (uint16_t)r3a03;
    uint16_t gain_ceil = ((uint16_t)(r3a18 & 0x03) << 8) | (uint16_t)r3a19;

    double elapsed_ms = (double)(esp_timer_get_time() - capture_started_us) / 1000.0;

    ESP_LOGI(TAG,
             "[AEC_DIAG] stage=%-14s frame=%u t=%6.1fms | "
             "exp=%4u lines (max=%4u) | "
             "gain=%5.2fx (ceil=0x%03x) | "
             "HTS=%4u VTS=%4u",
             stage, frame_idx, elapsed_ms,
             (unsigned)exp_raw, (unsigned)aec_max,
             (double)gain_x, (unsigned)gain_ceil,
             (unsigned)hts, (unsigned)vts);
}
#endif

static bool capture_deadline_expired(int64_t capture_deadline_us)
{
    return esp_timer_get_time() >= capture_deadline_us;
}

static uint32_t remaining_timeout_ms(int64_t capture_deadline_us)
{
    const int64_t remaining_us = capture_deadline_us - esp_timer_get_time();
    if (remaining_us <= 0) {
        return 0;
    }
    return (uint32_t)((remaining_us + 999LL) / 1000LL);
}

static esp_err_t discard_frames(sensor_t *sensor, unsigned count,
                                const char *reason, int64_t capture_started_us,
                                int64_t capture_deadline_us)
{
    (void)sensor;
    (void)capture_started_us;
    for (unsigned i = 0; i < count; ++i) {
        uint32_t rem_ms = remaining_timeout_ms(capture_deadline_us);
        if (rem_ms == 0) {
            ESP_LOGE(TAG, "%s exceeded capture deadline before frame %u/%u",
                     reason, i + 1U, count);
            return ESP_ERR_TIMEOUT;
        }
        camera_fb_t *frame = esp_camera_fb_get_timeout(rem_ms);
        if (!frame) {
            ESP_LOGE(TAG, "%s frame %u/%u failed", reason, i + 1U, count);
            return capture_deadline_expired(capture_deadline_us) ? ESP_ERR_TIMEOUT : ESP_FAIL;
        }
#if CONFIG_LOG_DEFAULT_LEVEL >= ESP_LOG_DEBUG
        log_sensor_diag(sensor, "CONVERGENCE", i + 1U, capture_started_us);
#endif
        esp_camera_fb_return(frame);
    }

    ESP_LOGI(TAG, "Discarded %u %s frame(s)", count, reason);
    return ESP_OK;
}

void camera_capture_release(camera_owned_jpeg_t *result)
{
    if (!result) {
        return;
    }
    if (result->data) {
        heap_caps_free(result->data);
    }
    memset(result, 0, sizeof(*result));
}

esp_err_t camera_capture_qxga_owned(camera_owned_jpeg_t *result)
{
    return camera_capture_qxga_owned_timeout(result, 4000);
}

esp_err_t camera_capture_qxga_owned_timeout(camera_owned_jpeg_t *result, int timeout_ms)
{
    return camera_capture_qxga_owned_tuned(result, NULL, timeout_ms);
}

esp_err_t camera_capture_qxga_owned_tuned(camera_owned_jpeg_t *result,
                                          const camera_tuning_t *tuning_in,
                                          int timeout_ms)
{
    if (!result || timeout_ms <= 0) {
        return ESP_ERR_INVALID_ARG;
    }
    camera_capture_release(result);
    static const camera_tuning_t baseline = CAMERA_TUNING_BASELINE;
    const camera_tuning_t tuning = tuning_in ? *tuning_in : baseline;
    const bool binned_xga = (tuning.frame_size_mode == 1);
    const framesize_t target_frame_size = binned_xga ? FRAMESIZE_XGA : FRAMESIZE_QXGA;
    const uint16_t expected_width = binned_xga ? 1024U : 2048U;
    const uint16_t expected_height = binned_xga ? 768U : 1536U;
    ESP_LOGI(TAG,
             "Camera profile %u (%s): gain_ceiling=0x%03x (%.2fx) max_exposure=%u lines jpeg_quality=%u",
             (unsigned)tuning.profile, binned_xga ? "XGA" : "QXGA",
             (unsigned)tuning.gain_ceiling,
             (double)tuning.gain_ceiling / 16.0,
             (unsigned)tuning.max_exposure_lines, (unsigned)tuning.jpeg_quality);

    bool camera_initialized = false;
    camera_fb_t *frame = NULL;
    int64_t capture_started_us = esp_timer_get_time();
    const int64_t capture_deadline_us =
        capture_started_us + (int64_t)timeout_ms * 1000LL;
    uint32_t power_ms = 0;
    uint32_t init_ms = 0;
    esp_err_t err = camera_power_enable();
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Camera rail enable failed: %s", esp_err_to_name(err));
        goto cleanup;
    }
    power_ms = (uint32_t)((esp_timer_get_time() - capture_started_us) / 1000LL);

    const camera_config_t config = {
        .pin_pwdn = CAM_PIN_PWDN,
        .pin_reset = CAM_PIN_RESET,
        .pin_xclk = CAM_PIN_XCLK,
        .pin_sccb_sda = CAM_PIN_SIOD,
        .pin_sccb_scl = CAM_PIN_SIOC,
        .pin_d7 = CAM_PIN_D7,
        .pin_d6 = CAM_PIN_D6,
        .pin_d5 = CAM_PIN_D5,
        .pin_d4 = CAM_PIN_D4,
        .pin_d3 = CAM_PIN_D3,
        .pin_d2 = CAM_PIN_D2,
        .pin_d1 = CAM_PIN_D1,
        .pin_d0 = CAM_PIN_D0,
        .pin_vsync = CAM_PIN_VSYNC,
        .pin_href = CAM_PIN_HREF,
        .pin_pclk = CAM_PIN_PCLK,
        .xclk_freq_hz = CAMERA_XCLK_HZ,
        .ledc_timer = LEDC_TIMER_0,
        .ledc_channel = LEDC_CHANNEL_0,
        .pixel_format = PIXFORMAT_JPEG,
        .frame_size = target_frame_size,
        .jpeg_quality = tuning.jpeg_quality,
        .fb_count = 2,
        .fb_location = CAMERA_FB_IN_PSRAM,
        .grab_mode = CAMERA_GRAB_LATEST,
    };

    esp_camera_set_defer_start(true);
    err = esp_camera_init(&config);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Camera initialization failed: %s", esp_err_to_name(err));
        goto cleanup;
    }
    camera_initialized = true;
    ESP_LOGI(TAG, "Camera timing init=%.1f ms",
             (double)(esp_timer_get_time() - capture_started_us) / 1000.0);

    sensor_t *sensor = esp_camera_sensor_get();
    if (!sensor || sensor->id.PID != OV5640_PID) {
        ESP_LOGE(TAG, "Expected OV5640 sensor is unavailable");
        err = ESP_ERR_NOT_SUPPORTED;
        goto cleanup;
    }

    int sensor_err = 0;
    sensor_err |= sensor->set_vflip(sensor, 1);
    sensor_err |= sensor->set_hmirror(sensor, 1);
    sensor_err |= sensor->set_gain_ctrl(sensor, 1);
    sensor_err |= sensor->set_exposure_ctrl(sensor, 1);
    sensor_err |= sensor->set_whitebal(sensor, 1);
    sensor_err |= sensor->set_awb_gain(sensor, 1);
    sensor_err |= sensor->set_wb_mode(sensor, 0);
    sensor_err |= sensor->set_denoise(sensor, CAMERA_DENOISE_LEVEL);
#if CONFIG_LOG_DEFAULT_LEVEL >= ESP_LOG_DEBUG
    int r5306 = sensor->get_reg(sensor, 0x5306, 0xff);
    int r5308 = sensor->get_reg(sensor, 0x5308, 0xff);
    ESP_LOGI(TAG, "OV5640 ISP denoise level=%d | reg[0x5308]=0x%02x (bit4_dns_en=%d) | reg[0x5306]=0x%02x (offset1=%d)",
             CAMERA_DENOISE_LEVEL, r5308, (r5308 >= 0 && (r5308 & 0x10)) ? 1 : 0, r5306, r5306);
#endif

    if (sensor_err != 0) {
        ESP_LOGE(TAG, "OV5640 automatic/orientation setup failed: %d", sensor_err);
        err = ESP_FAIL;
        goto cleanup;
    }

    err = ov5640_apply_full_readout_fix(
        sensor, target_frame_size, 0, false);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "OV5640 full-readout setup failed: %s",
                 esp_err_to_name(err));
        goto cleanup;
    }

    ov5640_aec_timing_t timing = {0};
    err = ov5640_configure_aec_timing(
        sensor, CAMERA_XCLK_HZ, CAMERA_MAINS_HZ, tuning.max_exposure_lines, &timing);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "OV5640 AEC timing setup failed: %s",
                 esp_err_to_name(err));
        goto cleanup;
    }

    err = ov5640_set_auto_gain_ceiling(sensor, tuning.gain_ceiling);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "OV5640 gain ceiling setup failed: %s",
                 esp_err_to_name(err));
        goto cleanup;
    }

    init_ms = (uint32_t)((esp_timer_get_time() - capture_started_us) / 1000LL);

#if CONFIG_LOG_DEFAULT_LEVEL >= ESP_LOG_DEBUG
    log_sensor_diag(sensor, "POST_INIT", 0, capture_started_us);
#endif

    camera_awb_gains_t awb_previous = read_awb_gains(sensor);
    camera_awb_gains_t awb_current = {0};
    uint32_t awb_extra_frames = 0;

    err = esp_camera_start();
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Camera start failed: %s", esp_err_to_name(err));
        goto cleanup;
    }

    int64_t stage_started_us = esp_timer_get_time();
    err = discard_frames(sensor,
                         CONFIG_SMART_DOORBELL_CAMERA_CONVERGENCE_FRAMES,
                         "AEC/AWB convergence", capture_started_us,
                         capture_deadline_us);
    if (err != ESP_OK) {
        goto cleanup;
    }
    ESP_LOGI(TAG, "Camera timing AEC/AWB=%0.1f ms total=%0.1f ms",
             (double)(esp_timer_get_time() - stage_started_us) / 1000.0,
             (double)(esp_timer_get_time() - capture_started_us) / 1000.0);

    ESP_LOGI(TAG,
             "%s timing: sysclk=%u HTS=%u VTS=%u max_exposure=%u gain_ceiling=0x%03x",
             binned_xga ? "XGA" : "QXGA",
             (unsigned)timing.sysclk_hz,
             (unsigned)timing.hts_lines,
             (unsigned)timing.vts_lines,
             (unsigned)timing.max_exposure_lines,
             (unsigned)tuning.gain_ceiling);

    stage_started_us = esp_timer_get_time();
    for (;;) {
        uint32_t rem_ms = remaining_timeout_ms(capture_deadline_us);
        if (rem_ms == 0) {
            ESP_LOGE(TAG, "Capture deadline expired before final %s frame",
                     binned_xga ? "XGA" : "QXGA");
            err = ESP_ERR_TIMEOUT;
            goto cleanup;
        }
        frame = esp_camera_fb_get_timeout(rem_ms);
        if (!jpeg_has_markers(frame) || frame->width != expected_width ||
            frame->height != expected_height) {
            ESP_LOGE(TAG, "%s capture failed or returned invalid JPEG (got %ux%u)",
                     binned_xga ? "XGA" : "QXGA",
                     frame ? (unsigned)frame->width : 0U,
                     frame ? (unsigned)frame->height : 0U);
            err = (!frame && capture_deadline_expired(capture_deadline_us))
                      ? ESP_ERR_TIMEOUT
                      : ESP_FAIL;
            goto cleanup;
        }

        /* A frame taken before white balance settles is green. */
        awb_current = read_awb_gains(sensor);
        if (!camera_awb_should_wait(&awb_previous, &awb_current, awb_extra_frames,
                                    remaining_timeout_ms(capture_deadline_us))) {
            break;
        }
        esp_camera_fb_return(frame);
        frame = NULL;
        awb_previous = awb_current;
        ++awb_extra_frames;
    }

    /*
     * Read first, as close to the frame as the SCCB allows. These are the AEC's
     * values as the frame is returned; with the scene steady they are the ones
     * the frame was exposed with.
     */
    uint16_t photo_exposure_lines = 0;
    uint16_t photo_gain_x16 = 0;
    const bool photo_sensor_values_valid =
        read_aec_state(sensor, &photo_exposure_lines, &photo_gain_x16);

#if CONFIG_LOG_DEFAULT_LEVEL >= ESP_LOG_DEBUG
    log_sensor_diag(sensor, "FINAL_CAPTURE",
                    CONFIG_SMART_DOORBELL_CAMERA_CONVERGENCE_FRAMES + 1,
                    capture_started_us);
#endif

    result->data = heap_caps_malloc(frame->len,
                                    MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!result->data) {
        ESP_LOGE(TAG, "Could not allocate %u-byte PSRAM JPEG copy",
                 (unsigned)frame->len);
        err = ESP_ERR_NO_MEM;
        goto cleanup;
    }
    memcpy(result->data, frame->buf, frame->len);
    result->size = frame->len;
    result->width = frame->width;
    result->height = frame->height;
    result->settings.tuning = tuning;
    result->settings.sensor_values_valid = photo_sensor_values_valid;
    result->settings.exposure_lines = photo_exposure_lines;
    result->settings.gain_x16 = photo_gain_x16;
    result->timing = (camera_capture_timing_t) {
        .power_ms = power_ms,
        .init_ms = init_ms,
        .total_ms = 0,
        .retried = false,
        .binned_xga = binned_xga,
        .awb_extra_frames = (uint8_t)awb_extra_frames,
        .awb_settled = camera_awb_settled(&awb_previous, &awb_current),
        .awb = awb_current,
    };
    if (photo_sensor_values_valid) {
        ESP_LOGI(TAG,
                 "Photo taken with profile %u: exposure=%u lines (%.1f ms) gain=%.2fx",
                 (unsigned)tuning.profile, (unsigned)photo_exposure_lines,
                 timing.hts_lines > 0 && timing.sysclk_hz > 0
                     ? (double)photo_exposure_lines * timing.hts_lines * 1000.0 /
                           timing.sysclk_hz
                     : 0.0,
                 (double)photo_gain_x16 / 16.0);
    } else {
        ESP_LOGW(TAG, "Could not read the photo's exposure and gain");
    }
    ESP_LOGI(TAG, "Camera timing final-frame-and-copy=%0.1f ms total=%0.1f ms",
             (double)(esp_timer_get_time() - stage_started_us) / 1000.0,
             (double)(esp_timer_get_time() - capture_started_us) / 1000.0);
    ESP_LOGI(TAG,
             "Copied %s JPEG to owned PSRAM: %ux%u len=%u",
             binned_xga ? "XGA" : "QXGA",
             (unsigned)frame->width, (unsigned)frame->height,
             (unsigned)frame->len);
    err = ESP_OK;

cleanup:
    if (frame) {
        esp_camera_fb_return(frame);
    }
    if (camera_initialized) {
        esp_err_t deinit_err = esp_camera_deinit();
        if (err == ESP_OK && deinit_err != ESP_OK) {
            err = deinit_err;
        }
    }
    esp_camera_set_defer_start(false);
    esp_err_t power_err = camera_power_disable();
    if (err == ESP_OK && power_err != ESP_OK) {
        err = power_err;
    }
    if (err == ESP_OK) {
        result->timing.total_ms =
            (uint32_t)((esp_timer_get_time() - capture_started_us) / 1000LL);
    } else {
        camera_capture_release(result);
    }
    ESP_LOGI(TAG,
             "Camera frame returned, driver stopped, and GPIO42/U9 disabled");
    return err;
}
