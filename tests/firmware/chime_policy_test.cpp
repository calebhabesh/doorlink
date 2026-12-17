#include "chime_policy.hpp"

#include <cstdint>
#include <cstdlib>
#include <iostream>

namespace {

using namespace doorbell::chime_policy;

int g_checks = 0;

void expect(bool condition, const char *description)
{
    ++g_checks;
    if (!condition) {
        std::cerr << "FAIL: " << description << '\n';
        std::exit(1);
    }
}

void test_nominal_battery_allows_9db_boost()
{
    const OverlapDecision at_threshold =
        evaluate_overlap_attenuation(9U, kOverlapBoostMinBatteryMv, false);
    expect(at_threshold.attenuation_db == 9U,
           "3750 mV without brownout latch selects 9 dB");
    expect(at_threshold.telemetry_flags == 0U,
           "3750 mV without brownout latch clears telemetry flags");
    expect(select_overlap_attenuation_db(9U, kOverlapBoostMinBatteryMv, false) ==
               9U,
           "select helper matches 9 dB decision at threshold");

    const OverlapDecision healthy =
        evaluate_overlap_attenuation(9U, 4150U, false);
    expect(healthy.attenuation_db == 9U && healthy.telemetry_flags == 0U,
           "healthy battery above 3750 mV keeps 9 dB and zero flags");
}

void test_low_and_missing_battery_fall_back_to_12db()
{
    const OverlapDecision just_below =
        evaluate_overlap_attenuation(9U, kOverlapBoostMinBatteryMv - 1U, false);
    expect(just_below.attenuation_db == kSafeFallbackAttenuationDb,
           "3749 mV clamps target 9 dB up to 12 dB");
    expect(just_below.telemetry_flags == kTelemetryFlagLowBatteryClamp,
           "3749 mV sets kTelemetryFlagLowBatteryClamp (16)");
    expect(select_overlap_attenuation_db(9U, 3500U, false) == 12U,
           "low battery select helper returns 12 dB");

    const OverlapDecision missing =
        evaluate_overlap_attenuation(9U, 0U, false);
    expect(missing.attenuation_db == kSafeFallbackAttenuationDb,
           "0 mV (missing reading) clamps target 9 dB up to 12 dB");
    expect(missing.telemetry_flags == kTelemetryFlagLowBatteryClamp,
           "0 mV sets kTelemetryFlagLowBatteryClamp (16)");
}

void test_brownout_latch_and_combined_flags()
{
    const OverlapDecision brownout_healthy =
        evaluate_overlap_attenuation(9U, 4100U, true);
    expect(brownout_healthy.attenuation_db == kSafeFallbackAttenuationDb,
           "brownout latch overrides 9 dB target to 12 dB on healthy battery");
    expect(brownout_healthy.telemetry_flags == kTelemetryFlagBrownoutLatch,
           "brownout latch sets kTelemetryFlagBrownoutLatch (8)");

    const OverlapDecision combined_low =
        evaluate_overlap_attenuation(9U, 3600U, true);
    expect(combined_low.attenuation_db == kSafeFallbackAttenuationDb,
           "brownout latch + low battery forces 12 dB");
    expect(combined_low.telemetry_flags ==
               (kTelemetryFlagBrownoutLatch | kTelemetryFlagLowBatteryClamp),
           "brownout latch + low battery sets both flags (24)");

    const OverlapDecision combined_missing =
        evaluate_overlap_attenuation(9U, 0U, true);
    expect(combined_missing.attenuation_db == kSafeFallbackAttenuationDb,
           "brownout latch + 0 mV forces 12 dB");
    expect(combined_missing.telemetry_flags == (8U | 16U),
           "brownout latch + 0 mV sets both flags (24)");
}

void test_target_bounds_clamping_and_higher_targets()
{
    expect(clamp_overlap_attenuation_db(0U) == kMinOverlapAttenuationDb,
           "clamp helper raises 0 dB to 9 dB");
    expect(clamp_overlap_attenuation_db(8U) == kMinOverlapAttenuationDb,
           "clamp helper raises 8 dB to 9 dB");
    expect(clamp_overlap_attenuation_db(25U) == kMaxOverlapAttenuationDb,
           "clamp helper caps 25 dB at 24 dB");

    const OverlapDecision below_min_healthy =
        evaluate_overlap_attenuation(4U, 4000U, false);
    expect(below_min_healthy.attenuation_db == 9U &&
               below_min_healthy.telemetry_flags == 0U,
           "target below 9 dB clamps to 9 dB when healthy");

    const OverlapDecision below_min_low =
        evaluate_overlap_attenuation(4U, 3600U, false);
    expect(below_min_low.attenuation_db == 12U &&
               below_min_low.telemetry_flags == kTelemetryFlagLowBatteryClamp,
           "target below 9 dB clamps to 12 dB on low battery");

    const OverlapDecision above_max_healthy =
        evaluate_overlap_attenuation(30U, 4000U, false);
    expect(above_max_healthy.attenuation_db == 24U &&
               above_max_healthy.telemetry_flags == 0U,
           "target above 24 dB clamps to 24 dB");

    const OverlapDecision higher_with_brownout =
        evaluate_overlap_attenuation(15U, 4000U, true);
    expect(higher_with_brownout.attenuation_db == 15U &&
               higher_with_brownout.telemetry_flags ==
                   kTelemetryFlagBrownoutLatch,
           "higher 15 dB target is preserved under brownout latch");

    const OverlapDecision higher_with_both =
        evaluate_overlap_attenuation(18U, 3400U, true);
    expect(higher_with_both.attenuation_db == 18U &&
               higher_with_both.telemetry_flags == (8U | 16U),
           "higher 18 dB target is preserved under brownout + low battery");
}

}  // namespace

int main()
{
    test_nominal_battery_allows_9db_boost();
    test_low_and_missing_battery_fall_back_to_12db();
    test_brownout_latch_and_combined_flags();
    test_target_bounds_clamping_and_higher_targets();
    std::cout << "chime policy: " << g_checks << " checks passed\n";
    return 0;
}
