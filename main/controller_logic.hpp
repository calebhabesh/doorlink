#pragma once

// Decision logic for DoorbellController that does not touch hardware, tasks,
// or the clock directly. Everything here takes time and pin levels as inputs,
// so tests/firmware/controller_logic_test.cpp compiles and runs it on a PC
// with the stub headers in tests/firmware/host/.

#include <algorithm>
#include <cstdint>

#include "esp_err.h"
#include "sdkconfig.h"
#include "services/power_manager.hpp"

namespace doorbell {

/**
 * Doorbell Product Policy Configuration.
 * Centralized policy limits governing visitor interaction and remote alerts.
 */
namespace DoorbellPolicy {
#ifndef CONFIG_SMART_DOORBELL_REPRESS_HOLD_TO_TALK_MS
#define CONFIG_SMART_DOORBELL_REPRESS_HOLD_TO_TALK_MS 1200
#endif
    constexpr std::int64_t kPttIdleTimeoutUs = 60000000LL;       // 60 seconds idle PTT session timeout
    constexpr std::int64_t kSessionAbsoluteMaxUs = 90000000LL;   // 90 seconds absolute session hard cap
    constexpr std::uint32_t kVisitorHoldMinimumMs = 1000;
    constexpr std::uint32_t kVisitorRecordingMaxMs = 15000;
    constexpr std::uint32_t kRepressChimeHoldHandoffMs =
        CONFIG_SMART_DOORBELL_REPRESS_HOLD_TO_TALK_MS;
    /** Session time kept back from the first greeting for its upload. */
    constexpr std::int64_t kGreetingUploadReserveMs = 10000;
    /** A button level must hold this long before it counts. */
    constexpr std::int64_t kButtonDebounceUs = 20000;
}

// int64_t is long on 64-bit hosts but long long on the ESP32, so keep
// arithmetic in int64_t rather than mixing in LL literals.
constexpr std::int64_t kUsPerMs = 1000;

// Keep WaitingForRelease last: tests iterate every state up to it.
enum class DeviceState : std::uint8_t {
    Booting,
    EarlyNotify,
    RfQuiesce,
    CameraPowerUp,
    Capturing,
    CameraPowerDown,
    RecordingVisitor,
    WifiReconnect,
    Uploading,
    ListeningForReply,
    ReplyArmed,
    PlayingReply,
    PreparingSleep,
    WaitingForRelease
};

constexpr const char *state_name(DeviceState state)
{
    switch (state) {
    case DeviceState::Booting:
        return "BOOTING";
    case DeviceState::EarlyNotify:
        return "EARLY_NOTIFY";
    case DeviceState::RfQuiesce:
        return "RF_QUIESCE";
    case DeviceState::CameraPowerUp:
        return "CAMERA_POWER_UP";
    case DeviceState::Capturing:
        return "CAPTURING";
    case DeviceState::CameraPowerDown:
        return "CAMERA_POWER_DOWN";
    case DeviceState::RecordingVisitor:
        return "RECORDING_VISITOR";
    case DeviceState::WifiReconnect:
        return "WIFI_RECONNECT";
    case DeviceState::Uploading:
        return "UPLOADING";
    case DeviceState::ListeningForReply:
        return "LISTENING_FOR_REPLY";
    case DeviceState::ReplyArmed:
        return "REPLY_ARMED";
    case DeviceState::PlayingReply:
        return "PLAYING_REPLY";
    case DeviceState::PreparingSleep:
        return "PREPARING_SLEEP";
    case DeviceState::WaitingForRelease:
        return "WAITING_FOR_RELEASE";
    }
    return "UNKNOWN";
}

/** States in which the Wi-Fi radio may be transmitting. */
constexpr bool state_uses_wifi_rf(DeviceState state)
{
    return state == DeviceState::EarlyNotify ||
           state == DeviceState::WifiReconnect ||
           state == DeviceState::Uploading ||
           state == DeviceState::ListeningForReply ||
           state == DeviceState::ReplyArmed ||
           state == DeviceState::PlayingReply;
}

/** States in which CAM_PWR_EN may be driving the camera rails. */
constexpr bool state_powers_camera(DeviceState state)
{
    return state == DeviceState::CameraPowerUp ||
           state == DeviceState::Capturing;
}

/**
 * Safety & Invariant Enforcement Assertions
 */
inline bool validate_invariant_pwr_01(bool wifi_rf_active, bool cam_pwr_en)
{
    // PWR-01: Wi-Fi RF active and CAM_PWR_EN must never be true simultaneously
    return !(wifi_rf_active && cam_pwr_en);
}

/**
 * Visitor Session state tracking.
 * Encapsulates multi-press interactions within a bounded time window.
 */
struct VisitorSession {
    char session_id[33]{0};
    std::uint32_t press_count{0};
    std::uint32_t alert_cycle_count{0};
    std::int64_t session_start_us{0};
    std::int64_t last_activity_us{0};
    std::int64_t last_button_press_us{0};

    bool early_notified{false};
    bool image_captured{false};
    bool image_uploaded{false};
    bool ptt_active{false};

    static constexpr std::int64_t kPttIdleTimeoutUs = DoorbellPolicy::kPttIdleTimeoutUs;
    static constexpr std::int64_t kSessionAbsoluteMaxUs = DoorbellPolicy::kSessionAbsoluteMaxUs;

    std::int64_t hard_deadline_us() const {
        if (session_start_us == 0) return 0;
        return session_start_us + kSessionAbsoluteMaxUs;
    }

    std::int64_t remaining_us(std::int64_t current_time_us) const {
        if (session_start_us == 0) return 0;
        const std::int64_t deadline = hard_deadline_us();
        return (std::max)(std::int64_t{0}, deadline - current_time_us);
    }

    /**
     * When the session ends unless more activity extends it: 60 s after the
     * last activity, but never past the 90 s cap. It only moves later. The
     * gateway is told this time, so the dashboard and the status LED agree.
     */
    std::int64_t end_us() const {
        if (session_start_us == 0) return 0;
        return (std::min)(last_activity_us + kPttIdleTimeoutUs, hard_deadline_us());
    }

    bool is_expired(std::int64_t current_time_us) const {
        return session_start_us == 0 || current_time_us >= end_us();
    }

    void touch_activity(std::int64_t current_time_us) {
        last_activity_us = current_time_us;
    }
};

/** Whole milliseconds left before a deadline, rounded up; 0 once it passes. */
constexpr int remaining_ms_until(std::int64_t deadline_us, std::int64_t now_us)
{
    return deadline_us - now_us <= 0
               ? 0
               : static_cast<int>((deadline_us - now_us + 999LL) / 1000LL);
}

struct RetryPolicy {
    unsigned attempts;
    std::uint32_t backoff_ms;
};

/**
 * Runs attempt(n, attempt_timeout_ms) up to policy.attempts times, all inside
 * one shared deadline of timeout_ms. Each attempt gets whatever time remains;
 * a backoff that would reach the deadline ends the loop with ESP_ERR_TIMEOUT
 * instead of starting an attempt with no time left.
 *
 * @param now_us   returns the current monotonic time in microseconds
 * @param sleep_ms blocks for the given number of milliseconds
 * @return ESP_OK on the first success, ESP_ERR_TIMEOUT when the deadline
 *         ends the loop, otherwise the last attempt's error
 */
template <typename NowUs, typename SleepMs, typename Attempt>
esp_err_t retry_within_deadline(const RetryPolicy &policy, int timeout_ms,
                                NowUs &&now_us, SleepMs &&sleep_ms,
                                Attempt &&attempt)
{
    if (timeout_ms <= 0) return ESP_ERR_TIMEOUT;
    const std::int64_t deadline_us =
        now_us() + static_cast<std::int64_t>(timeout_ms) * 1000LL;
    esp_err_t err = ESP_FAIL;
    for (unsigned n = 1; n <= policy.attempts; ++n) {
        const int attempt_timeout_ms = remaining_ms_until(deadline_us, now_us());
        if (attempt_timeout_ms <= 0) return ESP_ERR_TIMEOUT;
        err = attempt(n, attempt_timeout_ms);
        if (err == ESP_OK) return ESP_OK;
        if (n < policy.attempts) {
            if (remaining_ms_until(deadline_us, now_us()) <=
                static_cast<int>(policy.backoff_ms)) {
                return ESP_ERR_TIMEOUT;
            }
            sleep_ms(policy.backoff_ms);
            if (now_us() >= deadline_us) return ESP_ERR_TIMEOUT;
        }
    }
    return err;
}

/**
 * Debounces the active-low doorbell button and reports each new press: a
 * debounced change from released (high) to pressed (low). A button still held
 * from the wake-up press starts out pressed, so it is not reported again.
 */
class ButtonEdgeDetector {
public:
    ButtonEdgeDetector(int initial_level, std::int64_t now_us)
        : stable_level_(initial_level),
          candidate_level_(initial_level),
          candidate_since_us_(now_us)
    {
    }

    /** @return true exactly once for each debounced press. */
    bool update(int raw_level, std::int64_t now_us)
    {
        if (raw_level != candidate_level_) {
            candidate_level_ = raw_level;
            candidate_since_us_ = now_us;
            return false;
        }
        if (now_us - candidate_since_us_ < DoorbellPolicy::kButtonDebounceUs ||
            candidate_level_ == stable_level_) {
            return false;
        }
        stable_level_ = candidate_level_;
        return stable_level_ == 0;
    }

private:
    int stable_level_;
    int candidate_level_;
    std::int64_t candidate_since_us_;
};

/** Reports a release once the button has read high for the debounce time. */
class ButtonReleaseDetector {
public:
    bool update(int raw_level, std::int64_t now_us)
    {
        if (raw_level == 0) {
            has_candidate_ = false;
            return false;
        }
        if (!has_candidate_) {
            has_candidate_ = true;
            candidate_since_us_ = now_us;
            return false;
        }
        return now_us - candidate_since_us_ >= DoorbellPolicy::kButtonDebounceUs;
    }

private:
    bool has_candidate_{false};
    std::int64_t candidate_since_us_{0};
};

/**
 * Recording budget for the greeting held from the wake-up press: up to the
 * recording maximum, keeping kGreetingUploadReserveMs of the session back so
 * the greeting can still be uploaded.
 */
inline int initial_greeting_budget_ms(std::int64_t session_remaining_us)
{
    return static_cast<int>((std::min)(
        static_cast<std::int64_t>(DoorbellPolicy::kVisitorRecordingMaxMs),
        (std::max)(std::int64_t{0},
                   session_remaining_us / kUsPerMs -
                       DoorbellPolicy::kGreetingUploadReserveMs)));
}

/** Only the first cycle of a button wake records a greeting with its photo. */
inline bool should_record_initial_greeting(std::uint32_t alert_cycle_count,
                                           bool initial_press, int budget_ms)
{
    return alert_cycle_count == 1 && initial_press &&
           budget_ms >= static_cast<int>(DoorbellPolicy::kVisitorHoldMinimumMs);
}

/** Longest recording a later press may hold for before the session ends. */
inline std::uint32_t followup_turn_max_ms(std::int64_t session_remaining_us)
{
    return static_cast<std::uint32_t>((std::min)(
        static_cast<std::int64_t>(DoorbellPolicy::kVisitorRecordingMaxMs),
        session_remaining_us / kUsPerMs));
}

/** A budget cut down to the time left before a deadline (0 once it passed). */
inline std::uint32_t budget_within_remaining_ms(int budget_ms,
                                                std::int64_t remaining_us)
{
    if (remaining_us <= 0) return 0;
    return static_cast<std::uint32_t>((std::min)(
        static_cast<std::int64_t>(budget_ms), remaining_us / kUsPerMs));
}

/**
 * The event a wake reports, or nullptr when the board should go straight back
 * to sleep (cold boot, recovery timer, or motion with PIR events disabled).
 */
constexpr const char *wake_event_type(WakeReason reason, bool pir_events_enabled)
{
    return reason == WakeReason::Button ? "DOORBELL_PRESS"
           : reason == WakeReason::Motion && pir_events_enabled ? "PIR_MOTION"
                                                                : nullptr;
}

}  // namespace doorbell
