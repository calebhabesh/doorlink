#pragma once

#include <stddef.h>
#include <stdbool.h>
#include <stdint.h>

#include "camera_tuning.h"
#include "esp_err.h"

#ifdef __cplusplus
extern "C" {
#endif

esp_err_t wifi_bringup_connect_bounded(void);
esp_err_t wifi_bringup_connect_bounded_timeout(int timeout_ms);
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
