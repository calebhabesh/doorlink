#pragma once

#include <stddef.h>
#include <stdbool.h>
#include <stdint.h>

#include "camera_tuning.h"
#include "esp_err.h"
#include "wifi_connect_detail.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    uint32_t connect_ms;
    bool cache_hit;
    bool cache_fallback;
    char auth_mode[25];
    wifi_connect_detail_t detail;
} wifi_connect_telemetry_t;

typedef struct {
    bool has_boot_to_app_ms;
    uint32_t boot_to_app_ms;
    bool has_battery_read_ms;
    uint32_t battery_read_ms;
    bool has_camera_init_ms;
    uint32_t camera_init_ms;
    bool has_camera_capture_ms;
    uint32_t camera_capture_ms;
    bool has_wifi_connect_ms;
    uint32_t wifi_connect_ms;
    bool has_press_to_trigger_ms;
    uint32_t press_to_trigger_ms;
    bool has_overlap_atten_db;
    uint32_t overlap_atten_db;
    bool has_telemetry_flags;
    uint32_t telemetry_flags;
    char wifi_auth_mode[25];
    char wifi_detail[WIFI_CONNECT_DETAIL_SIZE];
} doorbell_telemetry_t;

esp_err_t wifi_bringup_connect_bounded(void);
esp_err_t wifi_bringup_connect_bounded_timeout(int timeout_ms);
esp_err_t wifi_bringup_get_connect_telemetry(wifi_connect_telemetry_t *out);
esp_err_t wifi_bringup_trigger_event(const char *event_id,
                                     const char *event_type,
                                     const char *device_id,
                                     const char *firmware_version,
                                     bool dispatch_alerts);
esp_err_t wifi_bringup_trigger_event_timeout(const char *event_id,
                                             const char *event_type,
                                             const char *device_id,
                                             const char *firmware_version,
                                             uint32_t battery_millivolts,
                                             uint32_t session_ends_in_ms,
                                             bool dispatch_alerts,
                                             int timeout_ms);
esp_err_t wifi_bringup_trigger_event_with_telemetry_timeout(
    const char *event_id,
    const char *event_type,
    const char *device_id,
    const char *firmware_version,
    uint32_t battery_millivolts,
    uint32_t session_ends_in_ms,
    bool dispatch_alerts,
    const doorbell_telemetry_t *telemetry,
    int timeout_ms);
esp_err_t wifi_bringup_upload_jpeg(const uint8_t *jpeg,
                                   size_t jpeg_len,
                                   const char *event_type,
                                   const char *event_id,
                                   const char *device_id,
                                   const char *firmware_version);
esp_err_t wifi_bringup_upload_jpeg_timeout(const uint8_t *jpeg,
                                           size_t jpeg_len,
                                           const char *event_type,
                                           const char *event_id,
                                           const char *device_id,
                                           const char *firmware_version,
                                           int timeout_ms);
esp_err_t wifi_bringup_upload_event_timeout(const uint8_t *jpeg,
                                            size_t jpeg_len,
                                            const uint8_t *audio,
                                            size_t audio_len,
                                            const char *event_type,
                                            const char *event_id,
                                            const char *device_id,
                                            const char *firmware_version,
                                            uint32_t battery_millivolts,
                                            const camera_photo_settings_t *photo_settings,
                                            int timeout_ms);
/*
 * GETs a gateway URL with the API key and copies a 200 response's body into
 * body (not NUL-terminated). A body larger than body_size is an error.
 */
esp_err_t wifi_bringup_get_gateway_body(const char *url, char *body,
                                        size_t body_size, size_t *body_len,
                                        int timeout_ms);
esp_err_t wifi_bringup_close_session(const char *session_id, int timeout_ms);
/* Tells the gateway the session ends ends_in_ms from now. */
esp_err_t wifi_bringup_report_session_end(const char *session_id,
                                          uint32_t ends_in_ms,
                                          int timeout_ms);
esp_err_t wifi_bringup_complete_press(const char *press_id,
                                      uint32_t duration_ms,
                                      int timeout_ms);
esp_err_t wifi_bringup_get_rssi(int *rssi_dbm);
esp_err_t wifi_bringup_stop_bounded(void);
void run_wifi_bringup(void);

#ifdef __cplusplus
}
#endif
