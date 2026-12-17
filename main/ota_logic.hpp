#pragma once

// Over-the-air update decisions that do not touch flash, Wi-Fi, or the clock.
// tests/firmware/ota_logic_test.cpp compiles and runs this on a PC, so keep it
// free of ESP-IDF headers.
//
// Trust model: the gateway's manifest is only a hint about what to download.
// ESP-IDF's signed-app check (CONFIG_SECURE_SIGNED_ON_UPDATE_NO_SECURE_BOOT)
// rejects any image not signed with the running app's key in esp_ota_end(), and
// the version is then re-read from the signed image itself.

#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>

#include "gateway_api.hpp"

namespace doorbell::ota {

/** Updates need this much battery so a long flash write cannot brown out. */
constexpr std::uint32_t kMinUpdateBatteryMillivolts = 3500;

/**
 * Failed downloads or verifications of one offered version before the device
 * stops trying it. The count lives in RTC memory, so it survives deep sleep but
 * not a reset. This stops a tampered or corrupt image being fetched every press.
 */
constexpr std::uint32_t kMaxInstallAttempts = 2;

/**
 * Firmware versions are plain increasing integers from version.txt. Anything
 * else, including the git-describe strings of pre-OTA builds, counts as 0 so
 * any numbered release replaces it.
 */
constexpr std::uint32_t parse_version(const char *text)
{
    if (text == nullptr || *text == '\0') return 0;
    std::uint64_t value = 0;
    for (const char *cursor = text; *cursor != '\0'; ++cursor) {
        if (*cursor < '0' || *cursor > '9') return 0;
        value = value * 10 + static_cast<std::uint64_t>(*cursor - '0');
        if (value > UINT32_MAX) return 0;
    }
    return static_cast<std::uint32_t>(value);
}

/** What the gateway offers. A zero version means nothing is offered. */
struct Manifest {
    std::uint32_t version{0};
    std::uint32_t size{0};
};

namespace detail = ::doorbell::gateway_api::json;

/**
 * Parses the gateway's flat manifest object, for example
 * {"version":2,"size":1712345,"url":"/api/firmware/images/2"}. Unknown members
 * are ignored; nested values, escapes, and malformed input are rejected.
 * version and size are both required and must be non-zero.
 */
inline bool parse_manifest(const char *json, std::size_t length, Manifest &out)
{
    if (json == nullptr) return false;
    const char *cursor = json;
    const char *const end = json + length;
    Manifest parsed{};
    bool have_version = false;
    bool have_size = false;

    detail::skip_space(cursor, end);
    if (cursor >= end || *cursor != '{') return false;
    ++cursor;
    detail::skip_space(cursor, end);
    if (cursor < end && *cursor == '}') return false;  // empty: nothing offered

    while (true) {
        const char *key = nullptr;
        std::size_t key_length = 0;
        detail::skip_space(cursor, end);
        if (!detail::read_string(cursor, end, key, key_length)) return false;
        detail::skip_space(cursor, end);
        if (cursor >= end || *cursor != ':') return false;
        ++cursor;
        detail::skip_space(cursor, end);
        if (cursor >= end) return false;

        if (*cursor == '"') {
            const char *ignored = nullptr;
            std::size_t ignored_length = 0;
            if (!detail::read_string(cursor, end, ignored, ignored_length)) {
                return false;
            }
            if (detail::key_is(key, key_length, "version") ||
                detail::key_is(key, key_length, "size")) {
                return false;  // must be numbers
            }
        } else if (*cursor >= '0' && *cursor <= '9') {
            std::uint32_t value = 0;
            if (!detail::read_unsigned(cursor, end, value)) return false;
            if (detail::key_is(key, key_length, "version")) {
                if (have_version) return false;
                parsed.version = value;
                have_version = true;
            } else if (detail::key_is(key, key_length, "size")) {
                if (have_size) return false;
                parsed.size = value;
                have_size = true;
            }
        } else if (!detail::skip_literal(cursor, end, "true") &&
                   !detail::skip_literal(cursor, end, "false") &&
                   !detail::skip_literal(cursor, end, "null")) {
            return false;  // negative numbers, objects, and arrays
        }

        detail::skip_space(cursor, end);
        if (cursor >= end) return false;
        if (*cursor == ',') {
            ++cursor;
            continue;
        }
        if (*cursor != '}') return false;
        ++cursor;
        break;
    }
    detail::skip_space(cursor, end);
    if (cursor != end) return false;
    if (!have_version || !have_size || parsed.version == 0 || parsed.size == 0) {
        return false;
    }
    out = parsed;
    return true;
}

enum class UpdateDecision : std::uint8_t {
    Install,
    NothingOffered,
    NotNewer,
    PreviouslyRolledBack,
    RepeatedlyFailed,
    TooLarge,
    BatteryUnknown,
    BatteryLow,
};

constexpr const char *decision_name(UpdateDecision decision)
{
    switch (decision) {
    case UpdateDecision::Install:
        return "install";
    case UpdateDecision::NothingOffered:
        return "nothing_offered";
    case UpdateDecision::NotNewer:
        return "not_newer";
    case UpdateDecision::PreviouslyRolledBack:
        return "previously_rolled_back";
    case UpdateDecision::RepeatedlyFailed:
        return "repeatedly_failed";
    case UpdateDecision::TooLarge:
        return "too_large";
    case UpdateDecision::BatteryUnknown:
        return "battery_unknown";
    case UpdateDecision::BatteryLow:
        return "battery_low";
    }
    return "unknown";
}

/**
 * Decides whether to download the offered image.
 *
 * rolled_back_version is the version this device already installed and then
 * rejected (its self-test failed or it crashed before confirming). The same
 * version is not fetched again; the gateway must offer a different one.
 * failed_attempts counts this offer's failed downloads since the last reset.
 * battery_millivolts is this wake's reading, or 0 if it failed.
 */
constexpr UpdateDecision decide_update(std::uint32_t running_version,
                                       Manifest offered,
                                       std::uint32_t rolled_back_version,
                                       std::uint32_t failed_attempts,
                                       std::uint32_t battery_millivolts,
                                       std::size_t slot_size_bytes)
{
    if (offered.version == 0) return UpdateDecision::NothingOffered;
    if (offered.version <= running_version) return UpdateDecision::NotNewer;
    if (offered.version == rolled_back_version) {
        return UpdateDecision::PreviouslyRolledBack;
    }
    if (failed_attempts >= kMaxInstallAttempts) {
        return UpdateDecision::RepeatedlyFailed;
    }
    if (offered.size == 0 || offered.size > slot_size_bytes) {
        return UpdateDecision::TooLarge;
    }
    if (battery_millivolts == 0) return UpdateDecision::BatteryUnknown;
    if (battery_millivolts < kMinUpdateBatteryMillivolts) {
        return UpdateDecision::BatteryLow;
    }
    return UpdateDecision::Install;
}

/**
 * The self-test report's detail, such as
 * "self_test_passed:cam_1820ms:awb_0563_0400_0699" (white-balance gains in hex,
 * 0400 = 1.0x) or "self_test_passed:cam_retry_3100ms:awb_...". The gateway must
 * accept it or the image rolls back: FirmwareController allows 64 characters of
 * [a-z0-9_:].
 */
inline const char *self_test_detail(char (&out)[64], bool retried,
                                    std::uint32_t capture_ms, std::uint16_t red,
                                    std::uint16_t green, std::uint16_t blue)
{
    std::snprintf(out, sizeof(out),
                  "self_test_passed:cam_%s%" PRIu32 "ms:awb_%04x_%04x_%04x",
                  retried ? "retry_" : "", capture_ms,
                  static_cast<unsigned>(red), static_cast<unsigned>(green),
                  static_cast<unsigned>(blue));
    return out;
}

// ESP-IDF app image layout: a 24-byte image header, an 8-byte header for the
// first segment, then esp_app_desc_t, whose 32-byte version string starts 16
// bytes in (after magic, secure_version and two reserved words).
constexpr std::uint8_t kImageMagic = 0xE9;
constexpr std::size_t kAppDescOffset = 0x20;
constexpr std::uint32_t kAppDescMagic = 0xABCD5432;
constexpr std::size_t kAppDescVersionOffset = 16;
constexpr std::size_t kAppDescVersionLength = 32;
/** Bytes of an image needed before its version can be read. */
constexpr std::size_t kImageVersionPrefixBytes =
    kAppDescOffset + kAppDescVersionOffset + kAppDescVersionLength;

/**
 * Reads the version string embedded in the first bytes of an app image so a
 * mismatched download can be abandoned early. Returns false for anything that
 * is not an ESP-IDF app image with a numbered version.
 */
inline bool image_version(const std::uint8_t *prefix, std::size_t length,
                          std::uint32_t &version)
{
    if (prefix == nullptr || length < kImageVersionPrefixBytes ||
        prefix[0] != kImageMagic) {
        return false;
    }
    const std::uint8_t *desc = prefix + kAppDescOffset;
    const std::uint32_t magic = static_cast<std::uint32_t>(desc[0]) |
                                (static_cast<std::uint32_t>(desc[1]) << 8) |
                                (static_cast<std::uint32_t>(desc[2]) << 16) |
                                (static_cast<std::uint32_t>(desc[3]) << 24);
    if (magic != kAppDescMagic) return false;

    char text[kAppDescVersionLength + 1]{};
    std::memcpy(text, desc + kAppDescVersionOffset, kAppDescVersionLength);
    text[kAppDescVersionLength] = '\0';
    version = parse_version(text);
    return version != 0;
}

/**
 * Builds a firmware endpoint URL from GATEWAY_API_URL, which ends in
 * "/api/events". For example "http://pi:8080/api/events" and "/manifest" give
 * "http://pi:8080/api/firmware/manifest". Returns false if the configured URL
 * does not have that shape or the result does not fit.
 */
inline bool firmware_url(const char *events_url, const char *suffix,
                         char *out, std::size_t out_size)
{
    return gateway_api::api_url(events_url, "/firmware", suffix, out, out_size);
}

}  // namespace doorbell::ota
