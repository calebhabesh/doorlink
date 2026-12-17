#include "doorbell_controller.hpp"

#include <cstdio>
#include <cstring>
#include <inttypes.h>
#include <new>

#include "board_pins.h"
#include "battery_monitor.h"
#include "chime_player.h"
#include "chime_policy.hpp"
#include "driver/gpio.h"
#include "esp_app_desc.h"
#include "esp_attr.h"
#include "esp_log.h"
#include "esp_random.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "ota_logic.hpp"
#include "ring_fade.h"
#include "sdkconfig.h"
#include "wake_stub.h"

namespace doorbell {
namespace {
constexpr const char *kTag = "DoorbellController";
constexpr RetryPolicy kCaptureRetry{2, 250};
constexpr RetryPolicy kTriggerRetry{2, 200};
constexpr RetryPolicy kUploadRetry{2, 500};
constexpr std::uint32_t kRingFadeInMs = 1800;
constexpr std::uint32_t kRingHoldMs = 2500;
constexpr std::uint32_t kRingFadeOutMs = 1800;
constexpr std::uint32_t kVisitorHoldMinimumMs =
    DoorbellPolicy::kVisitorHoldMinimumMs;
constexpr std::uint32_t kRepressChimeHoldHandoffMs =
    DoorbellPolicy::kRepressChimeHoldHandoffMs;
constexpr std::uint32_t kChimeDrainBeforeSleepMs = 4000;
constexpr std::int64_t kGreetingTaskHardLimitUs = 35000000LL;
constexpr std::uint32_t kGreetingStopGraceMs = 750;
portMUX_TYPE s_button_turn_lock = portMUX_INITIALIZER_UNLOCKED;

class CameraSpeakerPowerBoundary final {
public:
    CameraSpeakerPowerBoundary()
    {
        chime_player_set_camera_overlap_mode(true);
    }

    ~CameraSpeakerPowerBoundary()
    {
        release();
    }

    void release()
    {
        if (active_) {
            chime_player_set_camera_overlap_mode(false);
            active_ = false;
        }
    }

    CameraSpeakerPowerBoundary(const CameraSpeakerPowerBoundary &) = delete;
    CameraSpeakerPowerBoundary &operator=(const CameraSpeakerPowerBoundary &) = delete;

private:
    bool active_{true};
};

#ifdef CONFIG_SMART_DOORBELL_ENABLE_PIR_EVENTS
constexpr bool kPirEventsEnabled = true;
#else
constexpr bool kPirEventsEnabled = false;
#endif

#ifndef DEVICE_ID
#define DEVICE_ID "smart-doorbell"
#endif

constexpr std::uint32_t kBrownoutCacheMagic = 0x42524f31U;  // "BRO1"
constexpr const char *kAudioNvsNamespace = "audio";
constexpr const char *kBrownoutNvsKey = "cam_ovl_safe";
RTC_DATA_ATTR std::uint32_t s_brownout_cache_magic = 0;
RTC_DATA_ATTR bool s_brownout_latched = false;

esp_err_t init_nvs_with_repair()
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES ||
        err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_LOGW(kTag, "NVS requires erase (%s); repairing",
                 esp_err_to_name(err));
        err = nvs_flash_erase();
        if (err == ESP_OK) {
            err = nvs_flash_init();
        }
    }
    return err;
}

bool resolve_brownout_latch()
{
    const bool brownout_reset = (esp_reset_reason() == ESP_RST_BROWNOUT);
    if (!brownout_reset && s_brownout_cache_magic == kBrownoutCacheMagic) {
        return s_brownout_latched;
    }

    const esp_err_t nvs_err = init_nvs_with_repair();
    if (nvs_err != ESP_OK) {
        ESP_LOGW(kTag,
                 "NVS unavailable for brownout latch (%s); defaulting safe=%d",
                 esp_err_to_name(nvs_err), brownout_reset ? 1 : 0);
        if (brownout_reset) {
            s_brownout_latched = true;
            s_brownout_cache_magic = kBrownoutCacheMagic;
        }
        return brownout_reset;
    }

    bool latched = brownout_reset;
    if (brownout_reset) {
        nvs_handle_t handle = 0;
        esp_err_t err = nvs_open(kAudioNvsNamespace, NVS_READWRITE, &handle);
        if (err == ESP_OK) {
            err = nvs_set_u8(handle, kBrownoutNvsKey, 1);
            if (err == ESP_OK) {
                err = nvs_commit(handle);
            }
            nvs_close(handle);
        }
        if (err != ESP_OK) {
            ESP_LOGW(kTag, "Could not persist brownout latch in NVS: %s",
                     esp_err_to_name(err));
        } else {
            ESP_LOGW(kTag, "Brownout reset detected; latched cam_ovl_safe=1");
        }
    } else {
        nvs_handle_t handle = 0;
        esp_err_t err = nvs_open(kAudioNvsNamespace, NVS_READONLY, &handle);
        if (err == ESP_OK) {
            std::uint8_t value = 0;
            err = nvs_get_u8(handle, kBrownoutNvsKey, &value);
            nvs_close(handle);
            if (err == ESP_OK) {
                latched = (value != 0);
            } else if (err != ESP_ERR_NVS_NOT_FOUND) {
                ESP_LOGW(kTag, "Could not read brownout latch from NVS: %s",
                         esp_err_to_name(err));
            }
        } else if (err != ESP_ERR_NVS_NOT_FOUND) {
            ESP_LOGW(kTag, "Could not open NVS audio namespace: %s",
                     esp_err_to_name(err));
        }
    }

    s_brownout_latched = latched;
    s_brownout_cache_magic = kBrownoutCacheMagic;
    return latched;
}

void make_event_id(char (&event_id)[33])
{
    std::snprintf(event_id, sizeof(event_id),
                  "%08" PRIx32 "%08" PRIx32 "%08" PRIx32 "%08" PRIx32,
                  esp_random(), esp_random(), esp_random(), esp_random());
}

void log_elapsed(const char *stage, std::int64_t started_us)
{
    ESP_LOGI(kTag, "Latency %s: %.1f ms since controller start", stage,
             static_cast<double>(esp_timer_get_time() - started_us) / 1000.0);
}

int remaining_deadline_ms(std::int64_t deadline_us)
{
    return remaining_ms_until(deadline_us, esp_timer_get_time());
}

std::int64_t monotonic_now_us()
{
    return esp_timer_get_time();
}

void sleep_ms(std::uint32_t delay_ms)
{
    vTaskDelay(pdMS_TO_TICKS(delay_ms));
}

struct GreetingCaptureTaskContext {
    AudioService *audio_service;
    RecordedAudio *greeting;
    SemaphoreHandle_t completion;
    std::uint32_t duration_ms;
    std::uint32_t recorded_duration_ms;
    std::int64_t session_start_us;
    std::int64_t absolute_deadline_us;
    std::atomic_bool *capture_window_active;
    esp_err_t result{ESP_FAIL};
};

void record_greeting_task(void *arg)
{
    auto *context = static_cast<GreetingCaptureTaskContext *>(arg);

    // The first chime owns I2S until its final sample. A visitor who wants to
    // leave a message keeps holding; the microphone starts immediately after.
    while (chime_player_is_playing() &&
           esp_timer_get_time() < context->absolute_deadline_us) {
        vTaskDelay(pdMS_TO_TICKS(20));
    }

    const std::int64_t remaining_us =
        context->absolute_deadline_us - esp_timer_get_time();
    if (remaining_us <=
        static_cast<std::int64_t>(kVisitorHoldMinimumMs) * 1000LL) {
        context->result = ESP_ERR_TIMEOUT;
        context->capture_window_active->store(false);
        xSemaphoreGive(context->completion);
        vTaskDelete(nullptr);
        return;
    }
    const std::uint32_t capture_duration_ms =
        static_cast<std::uint32_t>((std::min)(
            static_cast<std::int64_t>(context->duration_ms),
            remaining_us / 1000LL));

    ESP_LOGI(kTag,
             "[MONOTONIC_TIMING] t=%.1f ms | STAGE_START: Visitor microphone recording",
             static_cast<double>(esp_timer_get_time() - context->session_start_us) /
                 1000.0);
    // The button ring is not touched here. Each press starts it, it stays at
    // full brightness while the button is held, and only the session's end
    // turns it off. Stopping it here cut the pulse short after every tap.
    context->result = context->audio_service->record_button_hold(
        *context->greeting, capture_duration_ms, kVisitorHoldMinimumMs,
        context->recorded_duration_ms, context->absolute_deadline_us);
    context->capture_window_active->store(false);
    xSemaphoreGive(context->completion);
    vTaskDelete(nullptr);
}

struct FollowupTurn {
    AudioService *audio_service;
    ConnectivityManager *connectivity;
    DoorbellController *controller;
    std::atomic_bool *capture_window_active;
    std::atomic_bool *shutting_down;
    std::atomic_bool *alert_request_in_flight;
    std::atomic_uint32_t *alert_tasks_active;
    std::atomic_uint32_t *latest_press_number;
    const char *session_id;
    const char *firmware_version;
    std::uint32_t press_number;
    std::int64_t press_started_us;
    std::atomic_bool edge_alert_finished{false};
    esp_err_t edge_alert_result{ESP_FAIL};
    std::uint32_t recorded_duration_ms{0};
    std::uint32_t max_duration_ms{0};
    RecordedAudio recording;
    esp_err_t result{ESP_FAIL};
};

void repress_edge_alert_task(void *arg)
{
    auto *turn = static_cast<FollowupTurn *>(arg);
    auto *active_tasks = turn->alert_tasks_active;
    bool owns_request = false;
    if (turn->shutting_down->load() || !turn->connectivity->connected()) {
        turn->edge_alert_result = ESP_ERR_INVALID_STATE;
    } else {
        bool expected = false;
        owns_request = turn->alert_request_in_flight->compare_exchange_strong(
            expected, true);
        if (!owns_request) {
            // A physical edge never waits behind another webhook request.
            turn->edge_alert_result = ESP_ERR_INVALID_STATE;
            ESP_LOGI(kTag,
                     "Repress press=%" PRIu32 " remote alert dropped: request already in flight",
                     turn->press_number);
        } else {
            char press_id[40];
            std::snprintf(press_id, sizeof(press_id), "%s-%" PRIu32,
                          turn->session_id, turn->press_number);
            ESP_LOGI(kTag,
                     "Repress press=%" PRIu32 " requesting immediate case-by-case global chime",
                     turn->press_number);
            turn->edge_alert_result = turn->connectivity->trigger(
                press_id, "DOORBELL_REPRESS", DEVICE_ID,
                turn->firmware_version, true, 750);
        }
    }
    if (owns_request) {
        turn->alert_request_in_flight->store(false);
    }
    turn->edge_alert_finished.store(true);
    active_tasks->fetch_sub(1);
    vTaskDelete(nullptr);
}

void complete_followup_turn(FollowupTurn *turn)
{
    SystemEvent ready{EventType::VisitorRecordingReady,
                      static_cast<std::uint32_t>(esp_timer_get_time() / 1000LL),
                      turn->result, turn};
    (void)turn->controller->post_event(ready);
    vTaskDelete(nullptr);
}

void record_followup_turn_task(void *arg)
{
    auto *turn = static_cast<FollowupTurn *>(arg);
    if (turn->shutting_down->load()) {
        turn->result = ESP_ERR_INVALID_STATE;
        complete_followup_turn(turn);
        return;
    }

    // A tap must never reserve the microphone or make a later press's chime
    // interruptible. Wait for this exact down-edge to remain continuously held
    // through the handoff threshold before touching audio arbitration.
    const std::int64_t handoff_us =
        turn->press_started_us +
        static_cast<std::int64_t>(kRepressChimeHoldHandoffMs) * 1000LL;
    ButtonReleaseDetector release;
    while (esp_timer_get_time() < handoff_us &&
           !turn->shutting_down->load()) {
        const std::int64_t now_us = esp_timer_get_time();
        if (turn->latest_press_number->load() != turn->press_number) {
            turn->result = ESP_OK;
            complete_followup_turn(turn);
            return;
        }
        if (release.update(gpio_get_level(DOORBELL_BUTTON_PIN), now_us)) {
            turn->result = ESP_OK;
            complete_followup_turn(turn);
            return;
        }
        vTaskDelay(pdMS_TO_TICKS(10));
    }

    if (turn->shutting_down->load()) {
        turn->result = ESP_ERR_INVALID_STATE;
        complete_followup_turn(turn);
        return;
    }
    if (turn->max_duration_ms < kVisitorHoldMinimumMs ||
        turn->latest_press_number->load() != turn->press_number ||
        gpio_get_level(DOORBELL_BUTTON_PIN) != 0) {
        turn->result = ESP_OK;
        complete_followup_turn(turn);
        return;
    }

    // Only a qualified continuous hold may wait for the microphone window.
    // Wait while it remains the latest physical press instead of timing out
    // behind an older turn and reporting a false recording failure.
    const std::int64_t turn_deadline_us =
        turn->press_started_us +
        static_cast<std::int64_t>(turn->max_duration_ms) * 1000LL;
    bool acquired = false;
    while (!turn->shutting_down->load() &&
           turn->latest_press_number->load() == turn->press_number &&
           esp_timer_get_time() < turn_deadline_us) {
        if (gpio_get_level(DOORBELL_BUTTON_PIN) != 0) {
            turn->result = ESP_OK;
            complete_followup_turn(turn);
            return;
        }
        bool expected = false;
        acquired = turn->capture_window_active->compare_exchange_strong(
            expected, true);
        if (acquired) break;
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    if (!acquired) {
        turn->result = turn->shutting_down->load()
                           ? ESP_ERR_INVALID_STATE
                           : ESP_OK;
        complete_followup_turn(turn);
        return;
    }

    if (turn->latest_press_number->load() != turn->press_number ||
        gpio_get_level(DOORBELL_BUTTON_PIN) != 0) {
        turn->capture_window_active->store(false);
        turn->result = ESP_OK;
        complete_followup_turn(turn);
        return;
    }

    ESP_LOGI(kTag,
             "Repress press=%" PRIu32 " held continuously for %u ms; arming visitor microphone",
             turn->press_number,
             static_cast<unsigned>(kRepressChimeHoldHandoffMs));
    bool yielded_chime = false;
    portENTER_CRITICAL(&s_button_turn_lock);
    if (turn->latest_press_number->load() == turn->press_number &&
        gpio_get_level(DOORBELL_BUTTON_PIN) == 0 &&
        chime_player_is_interruptible()) {
        chime_player_request_stop();
        yielded_chime = true;
    }
    portEXIT_CRITICAL(&s_button_turn_lock);
    if (yielded_chime) {
        ESP_LOGI(kTag, "Repress press=%" PRIu32
                       " yielding its local chime to visitor microphone",
                 turn->press_number);
    }
    while (chime_player_is_playing() &&
           !turn->shutting_down->load() &&
           turn->latest_press_number->load() == turn->press_number) {
        vTaskDelay(pdMS_TO_TICKS(10));
    }

    if (turn->shutting_down->load() ||
        turn->latest_press_number->load() != turn->press_number ||
        gpio_get_level(DOORBELL_BUTTON_PIN) != 0) {
        turn->capture_window_active->store(false);
        turn->result = turn->shutting_down->load()
                           ? ESP_ERR_INVALID_STATE
                           : ESP_OK;
        complete_followup_turn(turn);
        return;
    }

    // record_button_hold() performs a final level check so a release during
    // I2S handoff remains a normal tap without an empty WAV.
    turn->result = turn->audio_service->record_button_hold(
        turn->recording, turn->max_duration_ms, kVisitorHoldMinimumMs,
        turn->recorded_duration_ms, turn_deadline_us);
    turn->capture_window_active->store(false);
    complete_followup_turn(turn);
}

const char *wake_name(WakeReason reason)
{
    switch (reason) {
    case WakeReason::ColdBoot:
        return "COLD_BOOT";
    case WakeReason::Button:
        return "BUTTON";
    case WakeReason::Motion:
        return "MOTION";
    case WakeReason::TimerRecovery:
        return "TIMER_RECOVERY";
    case WakeReason::Other:
        return "OTHER";
    }
    return "UNKNOWN";
}
}  // namespace

DoorbellController::DoorbellController()
{
    event_queue_ = xQueueCreate(24, sizeof(SystemEvent));
    if (!event_queue_) {
        ESP_LOGE(kTag, "Failed to create system event queue");
    }
}

DoorbellController::~DoorbellController()
{
    if (event_queue_) {
        vQueueDelete(event_queue_);
        event_queue_ = nullptr;
    }
}

esp_err_t DoorbellController::post_event(const SystemEvent &event)
{
    if (!event_queue_) {
        return ESP_ERR_INVALID_STATE;
    }
    if (xQueueSend(event_queue_, &event, pdMS_TO_TICKS(10)) != pdTRUE) {
        ESP_LOGW(kTag, "Event queue full, dropped event type %d",
                 static_cast<int>(event.type));
        return ESP_ERR_TIMEOUT;
    }
    return ESP_OK;
}

void DoorbellController::set_state(DeviceState state)
{
    state_ = state;
    wifi_rf_active_ = state_uses_wifi_rf(state);
    cam_pwr_active_ = state_powers_camera(state);

    if (!validate_invariant_pwr_01(wifi_rf_active_, cam_pwr_active_)) {
        ESP_LOGE(kTag, "CRITICAL INVARIANT VIOLATION: PWR-01 violated! (RF=%d, CAM=%d)",
                 wifi_rf_active_, cam_pwr_active_);
    }

    ESP_LOGI(kTag, "State -> %s (RF=%d, CAM=%d)", state_name(state_),
             wifi_rf_active_, cam_pwr_active_);
}

esp_err_t DoorbellController::capture_with_retry(CapturedImage &image, int timeout_ms)
{
    return retry_within_deadline(
        kCaptureRetry, timeout_ms, monotonic_now_us, sleep_ms,
        [&](unsigned attempt, int attempt_timeout_ms) {
            ESP_LOGI(kTag, "Capture attempt %u/%u (remaining=%d ms)", attempt,
                     kCaptureRetry.attempts, attempt_timeout_ms);
            return camera_.capture(image, attempt_timeout_ms);
        });
}

esp_err_t DoorbellController::upload_with_retry(const CapturedImage *image,
                                                const RecordedAudio *audio,
                                                const char *event_type,
                                                const char *event_id,
                                                const char *device_id,
                                                const char *firmware_version,
                                                int timeout_ms)
{
    return retry_within_deadline(
        kUploadRetry, timeout_ms, monotonic_now_us, sleep_ms,
        [&](unsigned attempt, int attempt_timeout_ms) {
            ESP_LOGI(kTag, "Upload attempt %u/%u (remaining=%d ms)", attempt,
                     kUploadRetry.attempts, attempt_timeout_ms);
            const esp_err_t err = connectivity_.upload(
                image, audio, event_type, event_id, device_id,
                firmware_version, attempt_timeout_ms);
            if (err != ESP_OK) {
                ESP_LOGW(kTag, "Upload attempt failed: %s", esp_err_to_name(err));
            }
            return err;
        });
}

esp_err_t DoorbellController::trigger_with_retry(
    const char *event_id, const char *event_type, const char *device_id,
    const char *firmware_version, bool dispatch_alerts, int timeout_ms,
    const doorbell_telemetry_t *telemetry)
{
    return retry_within_deadline(
        kTriggerRetry, timeout_ms, monotonic_now_us, sleep_ms,
        [&](unsigned attempt, int attempt_timeout_ms) {
            ESP_LOGI(kTag, "Early trigger attempt %u/%u (remaining=%d ms)",
                     attempt, kTriggerRetry.attempts, attempt_timeout_ms);
            return connectivity_.trigger(event_id, event_type, device_id,
                                         firmware_version, dispatch_alerts,
                                         attempt_timeout_ms, telemetry);
        });
}

esp_err_t DoorbellController::handle_early_notify(
    const char *event_id, const char *event_type, const char *firmware_version,
    bool dispatch_alerts, int remaining_ms,
    const doorbell_telemetry_t *telemetry)
{
    if (remaining_ms <= 0) return ESP_ERR_TIMEOUT;
    const std::int64_t stage_deadline_us =
        esp_timer_get_time() + static_cast<std::int64_t>(remaining_ms) * 1000LL;
    set_state(DeviceState::EarlyNotify);
    int wifi_timeout = (std::min)(10000, remaining_deadline_ms(stage_deadline_us));
    if (wifi_timeout <= 0) return ESP_ERR_TIMEOUT;
    const std::int64_t wifi_started_us = esp_timer_get_time();
    esp_err_t err = connectivity_.connect(wifi_timeout);
    const std::uint32_t wifi_wall_ms = static_cast<std::uint32_t>(
        (esp_timer_get_time() - wifi_started_us) / 1000LL);
    doorbell_telemetry_t effective_telemetry{};
    const doorbell_telemetry_t *telemetry_to_send = telemetry;
    if (err == ESP_OK) {
        if (telemetry != nullptr) {
            effective_telemetry = *telemetry;
            const wifi_connect_telemetry_t conn_telem =
                connectivity_.last_connect_telemetry();
            effective_telemetry.has_wifi_connect_ms = true;
            effective_telemetry.wifi_connect_ms =
                conn_telem.connect_ms > 0 ? conn_telem.connect_ms : wifi_wall_ms;
            effective_telemetry.has_telemetry_flags = true;
            if (conn_telem.cache_hit) {
                effective_telemetry.telemetry_flags |= (1U << 1);
            }
            if (conn_telem.cache_fallback || !conn_telem.cache_hit) {
                effective_telemetry.telemetry_flags |= (1U << 2);
            }
            std::snprintf(effective_telemetry.wifi_auth_mode,
                          sizeof(effective_telemetry.wifi_auth_mode), "%s",
                          conn_telem.auth_mode);
            (void)wifi_connect_detail_format(
                &conn_telem.detail, effective_telemetry.wifi_detail,
                sizeof(effective_telemetry.wifi_detail));
            const std::uint32_t app_elapsed_ms = static_cast<std::uint32_t>(
                (esp_timer_get_time() - controller_started_us_) / 1000LL);
            effective_telemetry.has_press_to_trigger_ms = true;
            effective_telemetry.press_to_trigger_ms =
                effective_telemetry.has_boot_to_app_ms
                    ? effective_telemetry.boot_to_app_ms + app_elapsed_ms
                    : app_elapsed_ms;
            telemetry_to_send = &effective_telemetry;
        }
        int trigger_timeout =
            (std::min)(5000, remaining_deadline_ms(stage_deadline_us));
        esp_err_t trigger_err = trigger_with_retry(
            event_id, event_type, DEVICE_ID, firmware_version,
            dispatch_alerts, trigger_timeout, telemetry_to_send);
        if (trigger_err == ESP_OK) {
            session_.early_notified = true;
        } else {
            ESP_LOGW(kTag, "Early trigger unconfirmed: %s", esp_err_to_name(trigger_err));
        }
    } else {
        ESP_LOGW(kTag, "Early Wi-Fi unavailable: %s", esp_err_to_name(err));
    }
    return err;
}

esp_err_t DoorbellController::handle_rf_quiesce()
{
    set_state(DeviceState::RfQuiesce);
    esp_err_t shutdown_err = connectivity_.shutdown();
    if (shutdown_err != ESP_OK) {
        ESP_LOGE(kTag, "Could not establish RF-off capture boundary: %s",
                 esp_err_to_name(shutdown_err));
    }
    return shutdown_err;
}

esp_err_t DoorbellController::handle_camera_capture(CapturedImage &image, int remaining_ms)
{
    if (remaining_ms <= 0) return ESP_ERR_TIMEOUT;
    set_state(DeviceState::CameraPowerUp);

    set_state(DeviceState::Capturing);
    int capture_timeout = (std::min)(4000, remaining_ms);
    esp_err_t err = capture_with_retry(image, capture_timeout);
    if (err == ESP_OK) {
        session_.image_captured = true;
    } else {
        ESP_LOGE(kTag, "Event capture abandoned: %s", esp_err_to_name(err));
    }

    set_state(DeviceState::CameraPowerDown);
    return err;
}

esp_err_t DoorbellController::handle_upload(const CapturedImage *image,
                                             const RecordedAudio *audio,
                                             const char *event_id,
                                             const char *event_type,
                                             const char *firmware_version,
                                             int remaining_ms)
{
    if (remaining_ms <= 0) return ESP_ERR_TIMEOUT;
    const std::int64_t stage_deadline_us =
        esp_timer_get_time() + static_cast<std::int64_t>(remaining_ms) * 1000LL;
    set_state(DeviceState::WifiReconnect);
    int wifi_timeout = (std::min)(10000, remaining_deadline_ms(stage_deadline_us));
    if (wifi_timeout <= 0) return ESP_ERR_TIMEOUT;
    esp_err_t err = connectivity_.connect(wifi_timeout);
    if (err != ESP_OK) {
        ESP_LOGE(kTag, "Event upload abandoned: %s", esp_err_to_name(err));
        return err;
    }

    set_state(DeviceState::Uploading);
    int upload_timeout =
        (std::min)(30000, remaining_deadline_ms(stage_deadline_us));
    err = upload_with_retry(image, audio, event_type, event_id, DEVICE_ID,
                            firmware_version, upload_timeout);
    if (err == ESP_OK) {
        if (image && image->valid()) session_.image_uploaded = true;
        ESP_LOGI(kTag, "%s event completed (image=%u bytes, audio=%u bytes, event_id=%s)",
                 event_type,
                 static_cast<unsigned>(image && image->valid() ? image->size() : 0),
                 static_cast<unsigned>(audio && audio->valid() ? audio->size() : 0),
                 event_id);
    } else {
        ESP_LOGE(kTag, "%s event failed: %s", event_type, esp_err_to_name(err));
    }
    return err;
}

void DoorbellController::start_followup_capture(std::uint32_t press_number,
                                                std::int64_t press_started_us)
{
    auto *turn = new (std::nothrow) FollowupTurn{
        .audio_service = &audio_,
        .connectivity = &connectivity_,
        .controller = this,
        .capture_window_active = &visitor_capture_window_active_,
        .shutting_down = &shutting_down_,
        .alert_request_in_flight = &repress_alert_request_in_flight_,
        .alert_tasks_active = &repress_alert_tasks_active_,
        .latest_press_number = &next_press_number_,
        .session_id = session_.session_id,
        .firmware_version = esp_app_get_description()->version,
        .press_number = press_number,
        .press_started_us = press_started_us,
        .recorded_duration_ms = 0,
        .max_duration_ms =
            followup_turn_max_ms(session_.remaining_us(press_started_us)),
        .recording = {},
        .result = ESP_FAIL,
    };
    if (!turn) {
        ESP_LOGE(kTag, "Could not allocate visitor turn metadata");
        pending_button_events_.fetch_sub(1);
        return;
    }
    outstanding_followup_turns_.fetch_add(1);

    SystemEvent started{EventType::ButtonPress,
                        static_cast<std::uint32_t>(press_started_us / 1000LL),
                        ESP_OK, turn};
    if (post_event(started) != ESP_OK) {
        pending_button_events_.fetch_sub(1);
    }
    repress_alert_tasks_active_.fetch_add(1);
    if (xTaskCreate(repress_edge_alert_task, "repress_alert", 4096, turn,
                    configMAX_PRIORITIES - 3, nullptr) != pdPASS) {
        repress_alert_tasks_active_.fetch_sub(1);
        turn->edge_alert_result = ESP_ERR_NO_MEM;
        turn->edge_alert_finished.store(true);
    }
    if (xTaskCreate(record_followup_turn_task, "visitor_hold", 4096, turn,
                    configMAX_PRIORITIES - 4, nullptr) != pdPASS) {
        turn->result = ESP_ERR_NO_MEM;
        SystemEvent ready{EventType::VisitorRecordingReady,
                          static_cast<std::uint32_t>(esp_timer_get_time() / 1000LL),
                          turn->result, turn};
        (void)post_event(ready);
    }
}

void DoorbellController::start_button_monitor()
{
    if (button_monitor_task_ != nullptr) {
        return;
    }
    button_monitor_running_ = true;
    xTaskCreate([](void *arg) {
        auto *self = static_cast<DoorbellController *>(arg);

        gpio_reset_pin(DOORBELL_BUTTON_PIN);
        gpio_set_direction(DOORBELL_BUTTON_PIN, GPIO_MODE_INPUT);
        gpio_pullup_en(DOORBELL_BUTTON_PIN);

        ButtonEdgeDetector button(gpio_get_level(DOORBELL_BUTTON_PIN),
                                  esp_timer_get_time());

        while (self->button_monitor_running_) {
            const int current_raw = gpio_get_level(DOORBELL_BUTTON_PIN);
            const int64_t now_us = esp_timer_get_time();

            if (button.update(current_raw, now_us)) {
                ESP_LOGI(kTag, "⚡ Button repress detected by ButtonMonitor!");

                // Publish the new physical edge before touching either
                // side of I2S. Older hold tasks must observe that they no
                // longer own the button, and any old microphone capture
                // must stop before this press can qualify for a new turn.
                portENTER_CRITICAL(&s_button_turn_lock);
                const std::uint32_t press_number =
                    self->next_press_number_.fetch_add(1) + 1;
                portEXIT_CRITICAL(&s_button_turn_lock);
                if (self->audio_.capture_active()) {
                    self->audio_.request_capture_stop();
                }

                // Every new down-edge is one press/possible visitor turn.
                // Repress audio is opportunistic and never queues behind
                // an active microphone or homeowner reply. If the local
                // chime already owns I2S, retrigger it in place so rapid
                // presses remain individually perceptible.
                (void)ring_animation_start(150, 1000, 300);
                const esp_err_t chime_err =
                    chime_player_play_repress_async();
                if (chime_err != ESP_OK) {
                    ESP_LOGW(kTag, "Could not start repress chime: %s",
                             esp_err_to_name(chime_err));
                }
                // Publish every physical edge. Its separate alert task
                // immediately asks the gateway to make the case-by-case
                // cooldown decision; lifecycle/media work may follow but
                // can never create a trailing webhook.
                self->pending_button_events_.fetch_add(1);
                self->start_followup_capture(press_number, now_us);
            }

            vTaskDelay(pdMS_TO_TICKS(10));
        }

        self->button_monitor_task_ = nullptr;
        vTaskDelete(NULL);
    }, "button_monitor", 3072, this, configMAX_PRIORITIES - 3, &button_monitor_task_);
}

void DoorbellController::stop_button_monitor()
{
    if (button_monitor_task_ != nullptr) {
        button_monitor_running_ = false;
        while (button_monitor_task_ != nullptr) {
            vTaskDelay(pdMS_TO_TICKS(10));
        }
    }
}

void DoorbellController::execute_alert_cycle(const char *event_type,
                                             const char *firmware_version,
                                             std::uint32_t press_number,
                                             bool dispatch_alerts)
{
    const int64_t now_start_us = esp_timer_get_time();
    int remaining_ms = static_cast<int>(session_.remaining_us(now_start_us) / 1000LL);
    if (session_.is_expired(now_start_us) || remaining_ms <= 0) {
        ESP_LOGW(kTag, "session=%s cycle=%" PRIu32 " ALERT_SKIPPED reason=session_deadline_reached",
                 session_.session_id, session_.alert_cycle_count + 1);
        return;
    }

    // Keep every chime request on the bounded camera-safe profile until this
    // cycle has either completed camera work or returned through an error path.
    CameraSpeakerPowerBoundary speaker_boundary;

    session_.alert_cycle_count++;
    alert_cycles_started_++;

    char cycle_event_id[40];
    std::snprintf(cycle_event_id, sizeof(cycle_event_id), "%s-%" PRIu32,
                  session_.session_id, press_number);

    ESP_LOGI(kTag, "[MONOTONIC_TIMING] t=%.1f ms | ALERT_START session=%s event_id=%s cycle=%" PRIu32 " type=%s remaining_time=%.1fs",
             static_cast<double>(now_start_us - session_.session_start_us) / 1000.0,
             session_.session_id, cycle_event_id, press_number, event_type,
             static_cast<double>(remaining_ms) / 1000.0);

    RecordedAudio greeting;
    // The initial turn shares this cycle's media upload. Follow-up turns are
    // captured from their own down-edges and uploaded independently.
    const int greeting_budget_ms = initial_greeting_budget_ms(
        session_.remaining_us(esp_timer_get_time()));
    const bool record_visitor_greeting = should_record_initial_greeting(
        session_.alert_cycle_count,
        std::strcmp(event_type, "DOORBELL_PRESS") == 0, greeting_budget_ms);

    StaticSemaphore_t greeting_completion_storage{};
    SemaphoreHandle_t greeting_completion = nullptr;
    GreetingCaptureTaskContext greeting_context{};
    bool greeting_task_started = false;
    const std::int64_t greeting_task_deadline_us = (std::min)(
        session_.hard_deadline_us(),
        esp_timer_get_time() + kGreetingTaskHardLimitUs);
    if (record_visitor_greeting) {
        visitor_capture_window_active_.store(true);
        greeting_completion =
            xSemaphoreCreateBinaryStatic(&greeting_completion_storage);
        greeting_context = {
            .audio_service = &audio_,
            .greeting = &greeting,
            .completion = greeting_completion,
            .duration_ms = static_cast<std::uint32_t>(greeting_budget_ms),
            .recorded_duration_ms = 0,
            .session_start_us = session_.session_start_us,
            .absolute_deadline_us = greeting_task_deadline_us,
            .capture_window_active = &visitor_capture_window_active_,
            .result = ESP_FAIL,
        };
        greeting_task_started =
            xTaskCreate(record_greeting_task, "visitor_audio", 4096,
                        &greeting_context, configMAX_PRIORITIES - 4,
                        nullptr) == pdPASS;
        if (!greeting_task_started) {
            ESP_LOGW(kTag,
                     "Could not start immediate visitor recording; using sequential fallback");
        }
    }

    auto finish_greeting_task = [&]() {
        if (!greeting_task_started) {
            return;
        }
        // The context and semaphore live on this stack, so the task must join
        // before returning. Both the worker and this join use the same absolute
        // deadline; a missed join enters fail-safe shutdown instead of keeping
        // the battery-powered unit awake indefinitely.
        const std::int64_t remaining_us =
            greeting_task_deadline_us - esp_timer_get_time();
        const TickType_t join_ticks = remaining_us > 0
            ? pdMS_TO_TICKS(static_cast<std::uint32_t>(
                  (remaining_us + 999LL) / 1000LL))
            : 0;
        if (xSemaphoreTake(greeting_completion, join_ticks) != pdTRUE) {
            ESP_LOGE(kTag,
                     "Visitor audio task missed its hard deadline; forcing safe shutdown");
            audio_.request_capture_stop();
            chime_player_request_stop();
            if (xSemaphoreTake(greeting_completion,
                               pdMS_TO_TICKS(kGreetingStopGraceMs)) != pdTRUE) {
                visitor_capture_window_active_.store(false);
                sleep();
            }
        }
        ESP_LOGI(kTag,
                 "[MONOTONIC_TIMING] t=%.1f ms | STAGE_COMPLETE: Visitor microphone recording",
                 static_cast<double>(esp_timer_get_time() -
                                     session_.session_start_us) /
                     1000.0);
        if (greeting_context.result != ESP_OK) {
            ESP_LOGW(kTag, "Visitor greeting unavailable; continuing image-only: %s",
                     esp_err_to_name(greeting_context.result));
        }
    };

    const bool initial_press = std::strcmp(event_type, "DOORBELL_PRESS") == 0;

    // Represses that can be handled immediately notify before optional snapshot
    // work. A queued lifecycle event is still registered, but dispatchAlerts=false
    // permanently prevents it from turning into a delayed whole-home chime.
    if (!initial_press) {
        (void)handle_early_notify(cycle_event_id, event_type, firmware_version,
                                  dispatch_alerts, remaining_ms);
        ESP_LOGI(kTag,
                 "[MONOTONIC_TIMING] t=%.1f ms | STAGE_COMPLETE: Repress registered (alerts=%s)",
                 static_cast<double>(esp_timer_get_time() -
                                     session_.session_start_us) /
                     1000.0,
                 dispatch_alerts ? "immediate" : "suppressed");
    }

    int64_t now_us = esp_timer_get_time();
    remaining_ms = static_cast<int>(session_.remaining_us(now_us) / 1000LL);
    if (remaining_ms <= 0) {
        ESP_LOGW(kTag,
                 "session=%s cycle=%" PRIu32 " ALERT_ABORTED stage=pre_capture reason=session_deadline_reached",
                 session_.session_id, session_.alert_cycle_count);
        finish_greeting_task();
        visitor_capture_window_active_.store(false);
        alert_cycles_finished_++;
        return;
    }

    // The first press reaches this boundary before any Wi-Fi connection or
    // HTTP request. A camera-safe -12 dB chime may continue through capture. A stale
    // snapshot cycle can begin with a normal -6 dB repress that was claimed
    // before this task classified it; only that higher-power stream must drain.
    if (chime_player_is_playing() &&
        !chime_player_camera_overlap_active()) {
        ESP_LOGI(kTag,
                 "Waiting for non-overlap local chime to finish before camera power-up");
        const esp_err_t chime_idle_err = chime_player_wait_until_idle(
            pdMS_TO_TICKS(static_cast<std::uint32_t>(remaining_ms)));
        if (chime_idle_err != ESP_OK) {
            ESP_LOGE(kTag,
                     "session=%s cycle=%" PRIu32 " ALERT_FAILED reason=speaker_camera_boundary_timeout",
                     session_.session_id, session_.alert_cycle_count);
            finish_greeting_task();
            visitor_capture_window_active_.store(false);
            alert_cycles_finished_++;
            return;
        }
    } else {
        ESP_LOGI(kTag,
                 "Camera-safe local chime may continue while camera starts");
    }
    ESP_LOGI(kTag,
             "[MONOTONIC_TIMING] t=%.1f ms | STAGE_COMPLETE: Camera-safe speaker boundary ready",
             static_cast<double>(esp_timer_get_time() - session_.session_start_us) /
                 1000.0);

    now_us = esp_timer_get_time();
    remaining_ms = static_cast<int>(session_.remaining_us(now_us) / 1000LL);
    if (remaining_ms <= 0) {
        ESP_LOGW(kTag,
                 "session=%s cycle=%" PRIu32 " ALERT_ABORTED stage=speaker_drain reason=session_deadline_reached",
                 session_.session_id, session_.alert_cycle_count);
        finish_greeting_task();
        visitor_capture_window_active_.store(false);
        alert_cycles_finished_++;
        return;
    }

    // PWR-01 boundary: ensure Wi-Fi RF is off before camera power-up.
    const esp_err_t shutdown_err = handle_rf_quiesce();
    if (shutdown_err != ESP_OK) {
        ESP_LOGE(kTag, "session=%s cycle=%" PRIu32 " ALERT_FAILED reason=rf_quiesce_failed",
                 session_.session_id, session_.alert_cycle_count);
        finish_greeting_task();
        visitor_capture_window_active_.store(false);
        alert_cycles_finished_++;
        return;
    }
    ESP_LOGI(kTag, "[MONOTONIC_TIMING] t=%.1f ms | STAGE_COMPLETE: RF Quiesced (Wi-Fi disabled for camera capture)",
             static_cast<double>(esp_timer_get_time() - session_.session_start_us) / 1000.0);

    // Capture the photo while the visitor greeting task waits for I2S or records.
    CapturedImage image;
    const std::int64_t cam_started_us = esp_timer_get_time();
    const esp_err_t capture_err = handle_camera_capture(image, remaining_ms);
    const std::uint32_t cam_capture_ms = static_cast<std::uint32_t>(
        (esp_timer_get_time() - cam_started_us) / 1000LL);
    speaker_boundary.release();
    if (initial_press) {
        press1_telemetry_.has_camera_capture_ms = true;
        press1_telemetry_.camera_capture_ms = cam_capture_ms;
        if (capture_err == ESP_OK && image.valid()) {
            const camera_capture_timing_t &cam_timing = image.timing();
            press1_telemetry_.has_camera_init_ms = true;
            press1_telemetry_.camera_init_ms = cam_timing.init_ms;
            press1_telemetry_.has_telemetry_flags = true;
            if (cam_timing.retried) {
                press1_telemetry_.telemetry_flags |= (1U << 0);
            }
            if (cam_timing.awb_extra_frames > 0) {
                press1_telemetry_.telemetry_flags |= (1U << 6);
            }
            if (!cam_timing.awb_settled) {
                press1_telemetry_.telemetry_flags |= (1U << 7);
            }
            if (cam_timing.binned_xga) {
                press1_telemetry_.telemetry_flags |= (1U << 5);
            }
        }
    }
    if (capture_err == ESP_OK && image.valid()) {
        ESP_LOGI(kTag,
                 "[MONOTONIC_TIMING] t=%.1f ms | STAGE_COMPLETE: Camera Photo Captured & Copied to PSRAM (SHUTTER CLOSE)",
                 static_cast<double>(esp_timer_get_time() -
                                     session_.session_start_us) /
                     1000.0);
    } else {
        ESP_LOGE(kTag,
                 "session=%s cycle=%" PRIu32 " ALERT_FAILED reason=camera_capture_failed",
                 session_.session_id, session_.alert_cycle_count);
    }

    // The first press deliberately captures before starting RF. This prevents
    // Wi-Fi/webhook latency from moving the shutter toward button release.
    if (initial_press) {
        now_us = esp_timer_get_time();
        remaining_ms = static_cast<int>(session_.remaining_us(now_us) / 1000LL);
        if (remaining_ms > 0) {
            (void)handle_early_notify(cycle_event_id, event_type,
                                      firmware_version, true, remaining_ms,
                                      &press1_telemetry_);
            ESP_LOGI(kTag,
                     "[MONOTONIC_TIMING] t=%.1f ms | STAGE_COMPLETE: Initial notification sent after shutter close",
                     static_cast<double>(esp_timer_get_time() -
                                         session_.session_start_us) /
                         1000.0);
        }
    }

    // Upload the owned image before joining a held-button recording. The
    // dashboard can therefore receive the snapshot while the visitor is still
    // holding the button; any retained WAV is attached in a second request.
    now_us = esp_timer_get_time();
    remaining_ms = static_cast<int>(session_.remaining_us(now_us) / 1000LL);
    esp_err_t image_upload_err = capture_err == ESP_OK
                                     ? ESP_ERR_TIMEOUT
                                     : capture_err;
    if (image.valid() && remaining_ms > 0) {
        ESP_LOGI(kTag, "Controller stack headroom before image upload: %u bytes",
                 static_cast<unsigned>(uxTaskGetStackHighWaterMark(nullptr)));
        image_upload_err = handle_upload(
            &image, nullptr, cycle_event_id, event_type, firmware_version,
            remaining_ms);
        ESP_LOGI(kTag, "Controller stack headroom after image upload: %u bytes",
                 static_cast<unsigned>(uxTaskGetStackHighWaterMark(nullptr)));
    }
    image.reset();

    finish_greeting_task();

    if (!greeting_task_started && record_visitor_greeting) {
        set_state(DeviceState::RecordingVisitor);
        std::uint32_t recorded_duration_ms = 0;
        const std::uint32_t fallback_budget_ms = budget_within_remaining_ms(
            greeting_budget_ms,
            session_.hard_deadline_us() - esp_timer_get_time());
        const esp_err_t audio_err =
            fallback_budget_ms >= kVisitorHoldMinimumMs
                ? audio_.record_button_hold(
                      greeting, fallback_budget_ms, kVisitorHoldMinimumMs,
                      recorded_duration_ms, session_.hard_deadline_us())
                : ESP_ERR_TIMEOUT;
        visitor_capture_window_active_.store(false);
        if (audio_err != ESP_OK) {
            ESP_LOGW(kTag,
                     "Visitor greeting unavailable; continuing without audio: %s",
                     esp_err_to_name(audio_err));
        }
    }

    esp_err_t audio_upload_err = ESP_OK;
    if (greeting.valid()) {
        now_us = esp_timer_get_time();
        remaining_ms = static_cast<int>(session_.remaining_us(now_us) / 1000LL);
        if (remaining_ms > 0) {
            audio_upload_err = handle_upload(
                nullptr, &greeting, cycle_event_id, event_type,
                firmware_version, remaining_ms);
        } else {
            audio_upload_err = ESP_ERR_TIMEOUT;
        }
    }
    greeting.reset();

    alert_cycles_finished_++;

    if (image_upload_err == ESP_OK && audio_upload_err == ESP_OK) {
        uploads_succeeded_++;
        ESP_LOGI(kTag, "session=%s cycle=%" PRIu32 " ALERT_COMPLETE outcome=success",
                 session_.session_id, session_.alert_cycle_count);
    } else {
        ESP_LOGW(kTag, "session=%s cycle=%" PRIu32 " ALERT_COMPLETE outcome=upload_failed",
                 session_.session_id, session_.alert_cycle_count);
    }
}

void DoorbellController::process_button_press_event(int64_t event_time_us,
                                                    void *turn_data)
{
    auto *turn = static_cast<FollowupTurn *>(turn_data);
    if (turn) {
        event_time_us = turn->press_started_us;
        pending_button_events_.fetch_sub(1);
    }
    const std::uint32_t press_number = turn ? turn->press_number
                                            : next_press_number_.fetch_add(1) + 1;
    session_.press_count = (std::max)(session_.press_count, press_number);
    session_.last_button_press_us = event_time_us;
    session_.touch_activity(esp_timer_get_time());

    const char *firmware_version = esp_app_get_description()->version;
    char press_id[40];
    std::snprintf(press_id, sizeof(press_id), "%s-%" PRIu32,
                  session_.session_id, press_number);
    while (turn && !turn->edge_alert_finished.load() &&
           !shutting_down_.load()) {
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    const bool edge_evaluated = turn && turn->edge_alert_result == ESP_OK;
    ESP_LOGI(kTag,
             "session=%s press=%" PRIu32 " followup=register_only global_alert=%s",
             session_.session_id, press_number,
             edge_evaluated ? "gateway_evaluated" : "edge_unavailable");
    if (!edge_evaluated) {
        // Persist lifecycle state, but never turn failed/late edge delivery
        // into a trailing whole-home chime.
        const int remaining_ms = static_cast<int>(
            session_.remaining_us(esp_timer_get_time()) / 1000LL);
        (void)handle_early_notify(press_id, "DOORBELL_REPRESS",
                                  firmware_version, false, remaining_ms);
    }
    set_state(DeviceState::ListeningForReply);
}

void DoorbellController::process_visitor_recording(
    void *turn_data, const char *firmware_version)
{
    auto *turn = static_cast<FollowupTurn *>(turn_data);
    if (!turn) return;
    while (!turn->edge_alert_finished.load() && !shutting_down_.load()) {
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    session_.touch_activity(esp_timer_get_time());
    char press_id[40];
    std::snprintf(press_id, sizeof(press_id), "%s-%" PRIu32,
                  session_.session_id, turn->press_number);
    if (connectivity_.connected()) {
        const esp_err_t complete_err = connectivity_.complete_press(
            press_id, turn->recorded_duration_ms);
        if (complete_err != ESP_OK) {
            ESP_LOGW(kTag, "Press completion was not acknowledged: %s",
                     esp_err_to_name(complete_err));
        }
    }
    if (turn->result == ESP_OK && turn->recording.valid()) {
        const int remaining_ms = static_cast<int>(
            session_.remaining_us(esp_timer_get_time()) / 1000LL);
        ESP_LOGI(kTag, "Uploading visitor recording for press=%" PRIu32
                       " duration=%u ms",
                 turn->press_number,
                 static_cast<unsigned>(turn->recorded_duration_ms));
        (void)handle_upload(nullptr, &turn->recording, press_id,
                            "DOORBELL_REPRESS", firmware_version, remaining_ms);
    } else if (turn->result != ESP_OK) {
        ESP_LOGW(kTag, "Visitor recording failed for press=%" PRIu32 ": %s",
                 turn->press_number, esp_err_to_name(turn->result));
    } else {
        ESP_LOGI(kTag, "Press=%" PRIu32 " was shorter than the voice threshold",
                 turn->press_number);
    }
    delete turn;
    outstanding_followup_turns_.fetch_sub(1);
    set_state(DeviceState::ListeningForReply);
}

void DoorbellController::handle_ptt_session()
{
    set_state(DeviceState::WifiReconnect);
    const int connect_timeout_ms = static_cast<int>((std::min)(
        10000000LL, session_.remaining_us(esp_timer_get_time())) / 1000LL);
    if (!connectivity_.connected() &&
        connectivity_.connect(connect_timeout_ms) != ESP_OK) {
        ESP_LOGW(kTag, "Reply window running without network connectivity");
    }

    const esp_err_t intercom_err = connectivity_.connected()
                                        ? intercom_.start(session_.session_id)
                                        : ESP_ERR_INVALID_STATE;
    if (intercom_err != ESP_OK) {
        ESP_LOGW(kTag, "Intercom control plane unavailable: %s",
                 esp_err_to_name(intercom_err));
    }
    session_.touch_activity(esp_timer_get_time());
    set_state(DeviceState::ListeningForReply);
    const char *firmware_version = esp_app_get_description()->version;
    IntercomCommand deferred_reply{};
    bool has_deferred_reply = false;
    std::int64_t reported_end_us = 0;

    while (!session_.is_expired(esp_timer_get_time())) {
        // The doorbell decides when the session ends. Tell the gateway each
        // time activity moves that end, so the dashboard counts down to the
        // moment the status LED goes out. A lost report is not retried; the
        // next activity sends a fresh one, and the close request ends it.
        const std::int64_t end_us = session_.end_us();
        if (end_us != reported_end_us) {
            reported_end_us = end_us;
            connectivity_.set_session_end_us(end_us);
            const esp_err_t end_err =
                connectivity_.report_session_end(session_.session_id);
            if (end_err != ESP_OK && connectivity_.connected()) {
                ESP_LOGW(kTag, "Session end report failed: %s",
                         esp_err_to_name(end_err));
            }
        }

        IntercomCommand command{};
        bool has_command = false;
        if (has_deferred_reply && !visitor_capture_window_active_.load()) {
            command = deferred_reply;
            has_deferred_reply = false;
            has_command = true;
        } else {
            has_command = intercom_.receive(command, 0);
        }
        if (has_command) {
            const int64_t command_time_us = esp_timer_get_time();
            session_.touch_activity(command_time_us);
            if (command.type == IntercomCommandType::StartReply) {
                session_.ptt_active = true;
                if (visitor_capture_window_active_.load()) {
                    ESP_LOGI(kTag,
                             "Homeowner reply armed and queued behind visitor recording");
                } else {
                    audio_.stop();
                    set_state(DeviceState::ReplyArmed);
                    ESP_LOGI(kTag, "Homeowner PTT armed");
                }
            } else if (command.type == IntercomCommandType::CancelReply) {
                session_.ptt_active = false;
                has_deferred_reply = false;
                set_state(DeviceState::ListeningForReply);
                ESP_LOGI(kTag, "Homeowner PTT cancelled");
            } else if (command.type == IntercomCommandType::PlayAudio) {
                if (visitor_capture_window_active_.load() ||
                    pending_button_events_.load() != 0) {
                    deferred_reply = command;
                    has_deferred_reply = true;
                    ESP_LOGI(kTag,
                             "Homeowner playback queued behind visitor/button activity");
                } else {
                    // Homeowner speech outranks a repress acknowledgement.
                    // The first chime cannot overlap this state because the
                    // reply window opens only after its completion.
                    if (chime_player_is_interruptible()) {
                        ESP_LOGI(kTag,
                                 "Homeowner reply interrupting local repress chime");
                        chime_player_request_stop();
                        const std::int64_t chime_stop_deadline =
                            esp_timer_get_time() + 500000LL;
                        while (chime_player_is_playing() &&
                               esp_timer_get_time() < chime_stop_deadline) {
                            vTaskDelay(pdMS_TO_TICKS(10));
                        }
                    }
                    audio_.stop();
                    session_.ptt_active = true;
                    set_state(DeviceState::PlayingReply);
                    const std::uint32_t max_playback_ms = static_cast<std::uint32_t>(
                        session_.remaining_us(esp_timer_get_time()) / 1000LL);
                    const esp_err_t play_err = intercom_.play_wav(
                        command, max_playback_ms);
                    if (play_err != ESP_OK) {
                        ESP_LOGE(kTag, "Homeowner reply playback failed: %s",
                                 esp_err_to_name(play_err));
                    }
                    session_.ptt_active = false;
                    session_.touch_activity(esp_timer_get_time());
                    set_state(DeviceState::ListeningForReply);
                }
            }
        }

        // Process lifecycle data in order. Alert eligibility is based on how
        // promptly this loop reaches the physical edge, so FIFO work cannot
        // manufacture a delayed whole-home ring from an old press.
        SystemEvent event;
        if (xQueueReceive(event_queue_, &event, pdMS_TO_TICKS(50)) == pdTRUE) {
            if (event.type == EventType::ButtonPress) {
                process_button_press_event(
                    static_cast<int64_t>(event.timestamp_ms) * 1000LL,
                    event.extra_data);
            } else if (event.type == EventType::VisitorRecordingReady) {
                process_visitor_recording(event.extra_data, firmware_version);
            }
        }
    }

    // The session is over: the lights go out as the dashboard's countdown
    // reaches zero. Closing, any update check and sleep follow with them off.
    session_lights_off();
    intercom_.stop();

    ESP_LOGI(kTag, "session=%s VISITOR_SESSION_EXPIRED total_presses=%" PRIu32 " cycles_started=%" PRIu32 " cycles_finished=%" PRIu32 " uploads_succeeded=%" PRIu32 " duration=%.1fs",
             session_.session_id, session_.press_count, alert_cycles_started_,
             alert_cycles_finished_, uploads_succeeded_,
             static_cast<double>(esp_timer_get_time() - session_.session_start_us) / 1000000.0);
}

void DoorbellController::session_lights_off()
{
    gpio_set_level(STATUS_LED_PIN, 0);
    ring_fade_stop();
}

void DoorbellController::refresh_camera_tuning()
{
    const std::int64_t started_us = esp_timer_get_time();
    camera_tuning_t offered{};
    esp_err_t err = connectivity_.fetch_camera_tuning(
        offered, DEVICE_ID,
        ota::parse_version(esp_app_get_description()->version));
    if (err == ESP_OK) err = camera_.store_tuning(offered);
    if (err != ESP_OK) {
        // The stored settings (or the baseline) stay in use.
        ESP_LOGW(kTag, "Camera settings not updated: %s", esp_err_to_name(err));
    }
    log_elapsed("camera settings check finished", started_us);
}

[[noreturn]] void DoorbellController::sleep()
{
    // Off before closing and any update check: the lights show the session,
    // not the shutdown work after it.
    session_lights_off();
    set_state(DeviceState::PreparingSleep);
    shutting_down_.store(true);
    stop_button_monitor();
    const std::int64_t alert_stop_deadline_us =
        esp_timer_get_time() + 1000000LL;
    while (repress_alert_tasks_active_.load() != 0 &&
           esp_timer_get_time() < alert_stop_deadline_us) {
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    if (chime_player_is_playing()) {
        ESP_LOGI(kTag,
                 "Session ended with a local chime active; draining it before sleep");
        const esp_err_t drain_err = chime_player_wait_until_idle(
            pdMS_TO_TICKS(kChimeDrainBeforeSleepMs));
        if (drain_err != ESP_OK) {
            // A wedged peripheral must not prevent bounded shutdown forever.
            // This is a fault fallback, not a normal chime interruption path.
            ESP_LOGE(kTag,
                     "Local chime did not drain before sleep; forcing audio shutdown");
            chime_player_request_stop();
            const std::int64_t stop_deadline_us =
                esp_timer_get_time() + 500000LL;
            while (chime_player_is_playing() &&
                   esp_timer_get_time() < stop_deadline_us) {
                vTaskDelay(pdMS_TO_TICKS(10));
            }
        }
    }
    audio_.request_capture_stop();
    const std::int64_t capture_stop_deadline = esp_timer_get_time() + 500000LL;
    while ((audio_.capture_active() || visitor_capture_window_active_.load()) &&
           esp_timer_get_time() < capture_stop_deadline) {
        vTaskDelay(pdMS_TO_TICKS(10));
    }
    visitor_capture_window_active_.store(false);
    audio_.stop();
    intercom_.stop();
    if (connectivity_.connected() && session_.session_id[0] != '\0') {
        const esp_err_t close_err = connectivity_.close_session(session_.session_id);
        if (close_err != ESP_OK) {
            ESP_LOGW(kTag, "Session close was not acknowledged: %s",
                     esp_err_to_name(close_err));
        }
        // The next press photographs before Wi-Fi is up, so its camera
        // settings are fetched now and stored for it.
        refresh_camera_tuning();
        // Check for firmware only after a visitor session, with Wi-Fi still
        // up. The install is bounded by its own deadline, and a button press
        // during it is not handled.
        if (ota_.check_and_install(connectivity_) == OtaService::CheckResult::Installed) {
            (void)connectivity_.shutdown();
            ring_fade_stop();
            power_.restart_for_update();
        }
    }
    (void)connectivity_.shutdown();
    ring_fade_stop();
    ota_.refuse_sleep_while_pending();

    set_state(DeviceState::WaitingForRelease);
    power_.enter_deep_sleep(kPirEventsEnabled);
}

[[noreturn]] void DoorbellController::run()
{
    const std::int64_t started_us = esp_timer_get_time();
    controller_started_us_ = started_us;
    press1_telemetry_ = doorbell_telemetry_t{};
    wake_stub_install();

    uint32_t boot_to_app_ms = 0;
    if (wake_stub_consume_boot_to_app_ms(&boot_to_app_ms)) {
        press1_telemetry_.has_boot_to_app_ms = true;
        press1_telemetry_.boot_to_app_ms = boot_to_app_ms;
    }

    const esp_err_t safe_err = power_.initialize_safe_state();
    if (safe_err != ESP_OK) {
        ESP_LOGE(kTag, "Safe-state initialization failed: %s",
                 esp_err_to_name(safe_err));
        sleep();
    }

    const bool brownout_latched = resolve_brownout_latch();

    // The first boot after an update is a software reset, so it would look
    // like a cold boot and go straight back to sleep. Confirm or reject the
    // new image first; sleep() refuses to sleep on an unconfirmed one.
    if (ota_.running_image_pending()) {
        ota_.confirm_or_roll_back(camera_, connectivity_);
        sleep();
    }

    const WakeReason reason = power_.wake_reason();

    set_state(DeviceState::Booting);
    ESP_LOGI(kTag, "Wake reason: %s", wake_name(reason));

    const char *event_type = wake_event_type(reason, kPirEventsEnabled);
    if (event_type == nullptr) {
        if (reason == WakeReason::Motion) {
            ESP_LOGW(kTag, "Ignoring PIR wake because production PIR events are disabled");
        }
        sleep();
    }

    // Read before Wi-Fi, camera, or speaker load so event-to-event telemetry
    // is sampled at a consistent point. Failure is non-fatal and simply omits
    // battery telemetry for this wake cycle.
    const std::int64_t bat_started_us = esp_timer_get_time();
    battery_measurement_t battery{};
    const esp_err_t battery_err = battery_monitor_read(&battery);
    press1_telemetry_.has_battery_read_ms = true;
    press1_telemetry_.battery_read_ms = static_cast<std::uint32_t>(
        (esp_timer_get_time() - bat_started_us) / 1000LL);
    if (battery_err == ESP_OK) {
        connectivity_.set_battery_millivolts(battery.millivolts);
    } else {
        ESP_LOGW(kTag, "Battery telemetry unavailable: %s",
                 esp_err_to_name(battery_err));
    }

    if (reason == WakeReason::Button) {
        gpio_set_level(STATUS_LED_PIN, 1);
        const esp_err_t fade_err = ring_animation_start(
            kRingFadeInMs, kRingHoldMs, kRingFadeOutMs);
        if (fade_err != ESP_OK) {
            ESP_LOGE(kTag, "GPIO48 fade-in failed: %s",
                     esp_err_to_name(fade_err));
        }
#ifdef CONFIG_SMART_DOORBELL_CAMERA_OVERLAP_ACK_ATTENUATION_DB
        constexpr unsigned kConfiguredOverlapAttenDb =
            CONFIG_SMART_DOORBELL_CAMERA_OVERLAP_ACK_ATTENUATION_DB;
#else
        constexpr unsigned kConfiguredOverlapAttenDb =
            chime_policy::kMinOverlapAttenuationDb;
#endif
        const chime_policy::OverlapDecision overlap_decision =
            chime_policy::evaluate_overlap_attenuation(
                kConfiguredOverlapAttenDb,
                battery_err == ESP_OK ? battery.millivolts : 0U,
                brownout_latched);
        chime_player_set_camera_overlap_attenuation_db(
            overlap_decision.attenuation_db);
        press1_telemetry_.has_overlap_atten_db = true;
        press1_telemetry_.overlap_atten_db = overlap_decision.attenuation_db;
        press1_telemetry_.has_telemetry_flags = true;
        press1_telemetry_.telemetry_flags = overlap_decision.telemetry_flags;

        // The first photo must not wait for a full-power chime. Arm the bounded
        // overlap profile before claiming I2S so this complete waveform can
        // safely continue through camera startup and capture.
        chime_player_set_camera_overlap_mode(true);
        const esp_err_t chime_err = chime_player_play_async();
        if (chime_err != ESP_OK) {
            ESP_LOGE(kTag, "Local chime playback failed: %s",
                     esp_err_to_name(chime_err));
        }
    } else if (reason == WakeReason::Motion) {
        gpio_set_level(STATUS_LED_PIN, 1);
    }

    // Initialize Visitor Session
    session_ = VisitorSession{};
    make_event_id(session_.session_id);
    session_.session_start_us = started_us;
    session_.last_button_press_us = started_us;
    session_.touch_activity(started_us);
    session_.press_count = 1;
    next_press_number_.store(1);
    connectivity_.set_session_end_us(session_.end_us());

    const char *firmware_version = esp_app_get_description()->version;
    ESP_LOGI(kTag, "Session started id=%s device=%s firmware=%s",
             session_.session_id, DEVICE_ID, firmware_version);

    // Start background button monitor task to capture represses while awake
    start_button_monitor();

    // Execute Alert Cycle #1
    execute_alert_cycle(event_type, firmware_version, 1);
    log_elapsed("initial alert cycle finished", started_us);

    // Enter PTT session / event loop. Repress alert eligibility is evaluated
    // per physical edge rather than through a shared queue/slot state.
    handle_ptt_session();

    sleep();
}


}  // namespace doorbell
