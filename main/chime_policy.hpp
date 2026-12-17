#pragma once

// Camera-overlap chime attenuation policy free of ESP-IDF/FreeRTOS headers so
// host tests can verify voltage and brownout clamping directly.

#include <cstdint>

namespace doorbell::chime_policy {

constexpr unsigned kMinOverlapAttenuationDb = 9U;
constexpr unsigned kMaxOverlapAttenuationDb = 24U;
constexpr unsigned kSafeFallbackAttenuationDb = 12U;
constexpr std::uint32_t kOverlapBoostMinBatteryMv = 3750U;

constexpr std::uint32_t kTelemetryFlagBrownoutLatch = (1U << 3);
constexpr std::uint32_t kTelemetryFlagLowBatteryClamp = (1U << 4);

struct OverlapDecision {
    unsigned attenuation_db{kSafeFallbackAttenuationDb};
    std::uint32_t telemetry_flags{0};
};

constexpr unsigned clamp_overlap_attenuation_db(unsigned db)
{
    if (db < kMinOverlapAttenuationDb) {
        return kMinOverlapAttenuationDb;
    }
    if (db > kMaxOverlapAttenuationDb) {
        return kMaxOverlapAttenuationDb;
    }
    return db;
}

constexpr OverlapDecision evaluate_overlap_attenuation(
    unsigned target_db,
    std::uint32_t battery_mv,
    bool brownout_latched)
{
    OverlapDecision decision{};
    decision.attenuation_db = clamp_overlap_attenuation_db(target_db);
    decision.telemetry_flags = 0U;

    if (brownout_latched) {
        if (decision.attenuation_db < kSafeFallbackAttenuationDb) {
            decision.attenuation_db = kSafeFallbackAttenuationDb;
        }
        decision.telemetry_flags |= kTelemetryFlagBrownoutLatch;
    }

    if (battery_mv == 0U || battery_mv < kOverlapBoostMinBatteryMv) {
        if (decision.attenuation_db < kSafeFallbackAttenuationDb) {
            decision.attenuation_db = kSafeFallbackAttenuationDb;
        }
        decision.telemetry_flags |= kTelemetryFlagLowBatteryClamp;
    }

    return decision;
}

constexpr unsigned select_overlap_attenuation_db(
    unsigned target_db,
    std::uint32_t battery_mv,
    bool brownout_latched)
{
    return evaluate_overlap_attenuation(
        target_db, battery_mv, brownout_latched).attenuation_db;
}

}  // namespace doorbell::chime_policy
