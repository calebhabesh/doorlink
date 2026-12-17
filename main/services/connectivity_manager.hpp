#pragma once

#include <atomic>
#include <cstdint>

#include "esp_err.h"
#include "services/camera_service.hpp"
#include "services/audio_service.hpp"
#include "wifi_bringup.h"

namespace doorbell {

class ConnectivityManager final {
public:
    ConnectivityManager() = default;
    ~ConnectivityManager();

    ConnectivityManager(const ConnectivityManager &) = delete;
    ConnectivityManager &operator=(const ConnectivityManager &) = delete;

    esp_err_t connect(int timeout_ms = 0);
    wifi_connect_telemetry_t last_connect_telemetry() const;
    esp_err_t trigger(const char *event_id, const char *event_type,
                      const char *device_id,
                      const char *firmware_version,
                      bool dispatch_alerts,
                      int timeout_ms = 0,
                      const doorbell_telemetry_t *telemetry = nullptr) const;
    esp_err_t upload(const CapturedImage *image, const RecordedAudio *audio,
                     const char *event_type,
                     const char *event_id, const char *device_id,
                     const char *firmware_version,
                     int timeout_ms = 0) const;
    /**
     * Asks the gateway which camera settings to use for the next visit's
     * photos. Fails unless the reply is complete and every value is valid.
     */
    esp_err_t fetch_camera_tuning(camera_tuning_t &tuning, const char *device_id,
                                  std::uint32_t running_version,
                                  int timeout_ms = 3000) const;
    esp_err_t shutdown();
    esp_err_t close_session(const char *session_id, int timeout_ms = 5000) const;
    esp_err_t complete_press(const char *press_id, std::uint32_t duration_ms,
                             int timeout_ms = 5000) const;
    /**
     * The session's current end on this wake's clock. Every alert sends the
     * time left, so the dashboard counts down to the moment the doorbell
     * actually stops listening.
     */
    void set_session_end_us(std::int64_t end_us) { session_end_us_.store(end_us); }
    /** Sends the time left in the session when activity moves its end. */
    esp_err_t report_session_end(const char *session_id,
                                 int timeout_ms = 1500) const;
    void set_battery_millivolts(std::uint32_t millivolts)
    {
        battery_millivolts_.store(millivolts);
    }
    /** This wake's battery reading, or 0 if it failed. */
    std::uint32_t battery_millivolts() const { return battery_millivolts_.load(); }
    bool connected() const { return connected_.load(); }

private:
    std::atomic_bool connected_{false};
    std::atomic_uint32_t battery_millivolts_{0};
    std::atomic<std::int64_t> session_end_us_{0};
    std::uint32_t session_ends_in_ms() const;
};

}  // namespace doorbell
