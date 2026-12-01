#include "controller_logic.hpp"

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <vector>

namespace {

using namespace doorbell;

int g_checks = 0;

void expect(bool condition, const char *description)
{
    ++g_checks;
    if (!condition) {
        std::cerr << "FAIL: " << description << '\n';
        std::exit(1);
    }
}

constexpr std::int64_t kMs = 1000;
constexpr std::int64_t kSec = 1000 * kMs;

// A clock the test advances by hand; attempts and backoff sleeps move it.
struct FakeClock {
    std::int64_t now_us{5 * kSec};
    std::vector<std::uint32_t> sleeps;
    std::vector<int> attempt_timeouts;
};

template <typename Attempt>
esp_err_t run_retry(FakeClock &clock, RetryPolicy policy, int timeout_ms,
                    Attempt attempt)
{
    return retry_within_deadline(
        policy, timeout_ms, [&] { return clock.now_us; },
        [&](std::uint32_t ms) {
            clock.sleeps.push_back(ms);
            clock.now_us += ms * kMs;
        },
        [&](unsigned n, int attempt_timeout_ms) {
            clock.attempt_timeouts.push_back(attempt_timeout_ms);
            return attempt(n, attempt_timeout_ms);
        });
}

void test_remaining_ms_rounds_up_and_clamps()
{
    expect(remaining_ms_until(10 * kMs, 10 * kMs) == 0, "no time left at the deadline");
    expect(remaining_ms_until(10 * kMs, 11 * kMs) == 0, "no time left after the deadline");
    expect(remaining_ms_until(10 * kMs, 10 * kMs - 1) == 1, "one microsecond rounds up to 1 ms");
    expect(remaining_ms_until(10 * kMs, 9 * kMs) == 1, "exact milliseconds are not inflated");
    expect(remaining_ms_until(10 * kMs, 9 * kMs - 1) == 2, "partial milliseconds round up");
}

void test_retry_returns_first_success_without_sleeping()
{
    FakeClock clock;
    const esp_err_t err = run_retry(clock, {2, 250}, 4000,
                                    [](unsigned, int) { return ESP_OK; });
    expect(err == ESP_OK, "first success is returned");
    expect(clock.attempt_timeouts.size() == 1, "no second attempt after success");
    expect(clock.attempt_timeouts[0] == 4000, "first attempt gets the whole budget");
    expect(clock.sleeps.empty(), "no backoff after success");
}

void test_retry_shares_one_deadline_across_attempts()
{
    FakeClock clock;
    const esp_err_t err = run_retry(clock, {2, 250}, 4000,
                                    [&](unsigned n, int) {
                                        clock.now_us += 1500 * kMs;
                                        return n == 2 ? ESP_OK : ESP_FAIL;
                                    });
    expect(err == ESP_OK, "second attempt can succeed");
    expect(clock.sleeps.size() == 1 && clock.sleeps[0] == 250, "backoff runs between attempts");
    expect(clock.attempt_timeouts.size() == 2, "two attempts ran");
    expect(clock.attempt_timeouts[1] == 4000 - 1500 - 250,
           "second attempt only gets the time left in the shared deadline");
}

void test_retry_returns_last_error_when_attempts_run_out()
{
    FakeClock clock;
    const esp_err_t err = run_retry(clock, {3, 100}, 10000,
                                    [](unsigned n, int) {
                                        return n == 3 ? ESP_ERR_INVALID_STATE : ESP_FAIL;
                                    });
    expect(err == ESP_ERR_INVALID_STATE, "last attempt's error is reported");
    expect(clock.attempt_timeouts.size() == 3, "every attempt ran");
    expect(clock.sleeps.size() == 2, "no backoff after the final attempt");
}

void test_retry_never_starts_with_no_budget()
{
    FakeClock clock;
    bool called = false;
    expect(run_retry(clock, {2, 250}, 0, [&](unsigned, int) {
               called = true;
               return ESP_OK;
           }) == ESP_ERR_TIMEOUT,
           "zero budget times out");
    expect(run_retry(clock, {2, 250}, -5, [&](unsigned, int) {
               called = true;
               return ESP_OK;
           }) == ESP_ERR_TIMEOUT,
           "negative budget times out");
    expect(!called, "no attempt runs without a budget");
}

void test_retry_skips_backoff_that_would_reach_the_deadline()
{
    FakeClock clock;
    const esp_err_t err = run_retry(clock, {2, 500}, 2000,
                                    [&](unsigned, int) {
                                        clock.now_us += 1600 * kMs;
                                        return ESP_FAIL;
                                    });
    expect(err == ESP_ERR_TIMEOUT, "backoff longer than the time left times out");
    expect(clock.attempt_timeouts.size() == 1, "no second attempt is started");
    expect(clock.sleeps.empty(), "the doomed backoff is not slept");
}

void test_retry_times_out_when_sleep_overruns_the_deadline()
{
    FakeClock clock;
    const esp_err_t err = retry_within_deadline(
        RetryPolicy{2, 200}, 1000, [&] { return clock.now_us; },
        [&](std::uint32_t) { clock.now_us += 2 * kSec; },
        [&](unsigned, int) {
            clock.now_us += 100 * kMs;
            return ESP_FAIL;
        });
    expect(err == ESP_ERR_TIMEOUT, "a late wake-up from backoff times out");
}

// Feeds a level that stays constant, sampled every 10 ms like the monitor task.
bool hold_level(ButtonEdgeDetector &button, int level, std::int64_t &now_us,
                std::int64_t duration_us)
{
    bool pressed = false;
    for (std::int64_t end = now_us + duration_us; now_us < end; now_us += 10 * kMs) {
        pressed = button.update(level, now_us) || pressed;
    }
    return pressed;
}

void test_button_reports_each_debounced_press_once()
{
    std::int64_t now = 0;
    ButtonEdgeDetector button(1, now);
    expect(!hold_level(button, 1, now, 100 * kMs), "idle released button is quiet");
    expect(hold_level(button, 0, now, 40 * kMs), "a held press is reported");
    expect(!hold_level(button, 0, now, 2 * kSec), "a long hold is reported only once");
    expect(!hold_level(button, 1, now, 40 * kMs), "release is not a press");
    expect(hold_level(button, 0, now, 40 * kMs), "the next press is reported");
}

void test_button_ignores_bounce_shorter_than_debounce()
{
    std::int64_t now = 0;
    ButtonEdgeDetector button(1, now);
    bool pressed = false;
    for (int i = 0; i < 20; ++i) {
        pressed = button.update(i % 2, now) || pressed;
        now += 10 * kMs;
    }
    expect(!pressed, "contact bounce never settles into a press");
    expect(!button.update(0, now), "first stable sample starts the debounce");
    expect(!button.update(0, now + 10 * kMs), "10 ms is not yet debounced");
    expect(button.update(0, now + 20 * kMs), "20 ms of low is a press");
}

void test_button_held_from_wake_is_not_a_new_press()
{
    std::int64_t now = 0;
    ButtonEdgeDetector button(0, now);
    expect(!hold_level(button, 0, now, 3 * kSec),
           "the press that woke the board is not reported again");
    expect(!hold_level(button, 1, now, 40 * kMs), "its release is quiet");
    expect(hold_level(button, 0, now, 40 * kMs), "a press after release is reported");
}

void test_release_detector_needs_a_continuous_high()
{
    ButtonReleaseDetector release;
    std::int64_t now = 0;
    expect(!release.update(0, now), "held button is not released");
    expect(!release.update(1, now += 10 * kMs), "first high sample only starts the window");
    expect(!release.update(0, now += 10 * kMs), "bounce back low resets the window");
    expect(!release.update(1, now += 10 * kMs), "window restarts");
    expect(!release.update(1, now += 10 * kMs), "10 ms of high is not a release");
    expect(release.update(1, now += 10 * kMs), "20 ms of high is a release");
}

void test_session_deadlines()
{
    VisitorSession unset{};
    expect(unset.is_expired(123), "a session that never started is expired");
    expect(unset.remaining_us(123) == 0, "a session that never started has no time");
    expect(unset.end_us() == 0, "a session that never started has no end");

    VisitorSession session{};
    const std::int64_t start = 7 * kSec;
    session.session_start_us = start;
    session.touch_activity(start);
    expect(session.remaining_us(start) == 90 * kSec, "sessions get 90 s");
    expect(session.remaining_us(start + 100 * kSec) == 0, "remaining time clamps at zero");
    expect(session.end_us() == start + 60 * kSec, "an idle session ends 60 s after it starts");

    expect(!session.is_expired(start + 59 * kSec), "active before the idle timeout");
    expect(session.is_expired(start + 60 * kSec), "60 s without activity ends the session");

    session.touch_activity(start + 20 * kSec);
    expect(session.end_us() == start + 80 * kSec, "activity moves the end 60 s past it");

    session.touch_activity(start + 50 * kSec);
    expect(session.end_us() == start + 90 * kSec, "the end stops at the 90 s cap");
    expect(!session.is_expired(start + 89 * kSec), "activity extends the idle window");
    expect(session.is_expired(start + 90 * kSec), "activity never extends past the 90 s cap");
}

void test_every_state_keeps_wifi_and_camera_apart()
{
    const auto last = static_cast<unsigned>(DeviceState::WaitingForRelease);
    for (unsigned value = 0; value <= last; ++value) {
        const auto state = static_cast<DeviceState>(value);
        expect(std::strcmp(state_name(state), "UNKNOWN") != 0, "every state has a name");
        expect(validate_invariant_pwr_01(state_uses_wifi_rf(state),
                                         state_powers_camera(state)),
               "PWR-01: no state uses Wi-Fi RF while the camera is powered");
    }
    expect(state_powers_camera(DeviceState::Capturing), "capture powers the camera");
    expect(!state_uses_wifi_rf(DeviceState::RfQuiesce), "RF quiesce turns the radio off");
    expect(!state_powers_camera(DeviceState::RfQuiesce), "camera is off while RF quiesces");
    expect(!state_powers_camera(DeviceState::CameraPowerDown), "camera power-down releases the rails");
    expect(state_uses_wifi_rf(DeviceState::Uploading), "upload uses the radio");
    expect(!validate_invariant_pwr_01(true, true), "the invariant rejects RF plus camera");
}

void test_recording_budgets()
{
    expect(initial_greeting_budget_ms(90 * kSec) == 15000, "greeting is capped at 15 s");
    expect(initial_greeting_budget_ms(20 * kSec) == 10000, "greeting keeps 10 s for upload");
    expect(initial_greeting_budget_ms(10500 * kMs) == 500, "short session leaves a short budget");
    expect(initial_greeting_budget_ms(5 * kSec) == 0, "budget never goes negative");

    expect(should_record_initial_greeting(1, true, 1000), "first press records with 1 s budget");
    expect(!should_record_initial_greeting(1, true, 999), "under 1 s is not worth recording");
    expect(!should_record_initial_greeting(2, true, 15000), "only the first cycle records");
    expect(!should_record_initial_greeting(1, false, 15000), "motion wakes do not record");

    expect(followup_turn_max_ms(90 * kSec) == 15000, "later presses are capped at 15 s");
    expect(followup_turn_max_ms(3500 * kMs) == 3500, "later presses stop at the session end");
    expect(followup_turn_max_ms(0) == 0, "no time left means no recording");

    expect(budget_within_remaining_ms(15000, 4 * kSec) == 4000, "budget is cut to time left");
    expect(budget_within_remaining_ms(2000, 10 * kSec) == 2000, "budget is kept when time allows");
    expect(budget_within_remaining_ms(15000, -1) == 0, "a passed deadline leaves nothing");
}

void test_wake_reasons()
{
    expect(std::strcmp(wake_event_type(WakeReason::Button, false), "DOORBELL_PRESS") == 0,
           "button wake is a doorbell press");
    expect(std::strcmp(wake_event_type(WakeReason::Motion, true), "PIR_MOTION") == 0,
           "motion wake reports motion when PIR events are on");
    expect(wake_event_type(WakeReason::Motion, false) == nullptr,
           "motion wake sleeps when PIR events are off");
    expect(wake_event_type(WakeReason::ColdBoot, true) == nullptr, "cold boot sleeps");
    expect(wake_event_type(WakeReason::TimerRecovery, true) == nullptr, "recovery timer sleeps");
    expect(wake_event_type(WakeReason::Other, true) == nullptr, "other wakes sleep");
}

}  // namespace

int main()
{
    test_remaining_ms_rounds_up_and_clamps();
    test_retry_returns_first_success_without_sleeping();
    test_retry_shares_one_deadline_across_attempts();
    test_retry_returns_last_error_when_attempts_run_out();
    test_retry_never_starts_with_no_budget();
    test_retry_skips_backoff_that_would_reach_the_deadline();
    test_retry_times_out_when_sleep_overruns_the_deadline();
    test_button_reports_each_debounced_press_once();
    test_button_ignores_bounce_shorter_than_debounce();
    test_button_held_from_wake_is_not_a_new_press();
    test_release_detector_needs_a_continuous_high();
    test_session_deadlines();
    test_every_state_keeps_wifi_and_camera_apart();
    test_recording_budgets();
    test_wake_reasons();
    std::cout << "controller logic: " << g_checks << " checks passed\n";
    return 0;
}
