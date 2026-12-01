#pragma once

#include <cstddef>
#include <cstdint>
#include <algorithm>

#include "esp_err.h"
#include "sdkconfig.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "controller_logic.hpp"


namespace doorbell {

/**
 * High-level System Event Types dispatched across tasks.
 */
enum class EventType : std::uint8_t {
    ButtonPress,
    ButtonRelease,
    VisitorRecordingReady,
    PirMotion,
    EarlyNotifyAck,
    EarlyNotifyFailed,
    CameraFrameReady,
    CameraCaptureFailed,
    UploadSuccess,
    UploadFailed,
    PttAudioReceived,
    PttSessionClose,
    SubsystemTimeout,
    HardSessionTimeout
};

/**
 * Strongly typed system event payload passed via FreeRTOS queue.
 */
struct SystemEvent {
    EventType type;
    std::uint32_t timestamp_ms;
    esp_err_t status{ESP_OK};
    void *extra_data{nullptr};
};

/**
 * Outcome tracking for remote alert cycles.
 */
enum class AlertCycleOutcome : std::uint8_t {
    Success,
    WifiFailure,
    CameraFailure,
    UploadFailure,
    SessionDeadline
};

}  // namespace doorbell
