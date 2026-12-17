#pragma once

// Camera settings decisions that do not touch the sensor, flash, or Wi-Fi.
// tests/firmware/camera_tuning_logic_test.cpp compiles and runs this on a PC,
// so keep it free of ESP-IDF headers.
//
// The gateway's settings are a suggestion: every value is range-checked here,
// and anything missing or invalid means the built-in baseline is used.

#include <cinttypes>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>

#include "camera_tuning.h"
#include "gateway_api.hpp"

namespace doorbell::camera_tuning {

constexpr camera_tuning_t kBaseline = CAMERA_TUNING_BASELINE;

/** 1.0x to 16x. The test profiles stop at 8x. */
constexpr std::uint16_t kMinGainCeiling = 0x10;
constexpr std::uint16_t kMaxGainCeiling = 0x100;
/**
 * A capped exposure must allow at least one 60 Hz flicker step (73 lines at
 * the QXGA timing: HTS 2844, VTS 1968, about 113.8 us per line) and at most
 * the frame (VTS - 4). 0 means no cap beyond the frame.
 */
constexpr std::uint16_t kMinExposureCapLines = 73;
constexpr std::uint16_t kMaxExposureCapLines = 1964;
/** Below 6 a noisy QXGA frame risks overflowing the camera's JPEG buffer. */
constexpr std::uint8_t kMinJpegQuality = 6;
constexpr std::uint8_t kMaxJpegQuality = 20;
/** 0 = QXGA (2048x1536), 1 = XGA 2x2 binned (1024x768). */
constexpr std::uint8_t kMaxFrameSizeMode = 1;

constexpr bool valid(const camera_tuning_t &tuning)
{
    return tuning.gain_ceiling >= kMinGainCeiling &&
           tuning.gain_ceiling <= kMaxGainCeiling &&
           (tuning.max_exposure_lines == 0 ||
            (tuning.max_exposure_lines >= kMinExposureCapLines &&
             tuning.max_exposure_lines <= kMaxExposureCapLines)) &&
           tuning.jpeg_quality >= kMinJpegQuality &&
           tuning.jpeg_quality <= kMaxJpegQuality &&
           tuning.frame_size_mode <= kMaxFrameSizeMode;
}

constexpr bool same(const camera_tuning_t &a, const camera_tuning_t &b)
{
    return a.profile == b.profile && a.jpeg_quality == b.jpeg_quality &&
           a.gain_ceiling == b.gain_ceiling &&
           a.max_exposure_lines == b.max_exposure_lines &&
           a.frame_size_mode == b.frame_size_mode;
}

/** The stored settings if they are valid, otherwise the baseline. */
constexpr camera_tuning_t effective(const camera_tuning_t *stored)
{
    return stored != nullptr && valid(*stored) ? *stored : kBaseline;
}

/**
 * Parses the gateway's flat settings object, for example
 * {"profile":2,"name":"fast","gainCeiling":96,"maxExposureLines":438,"jpegQuality":10}.
 * The four numbers are required and must be valid together; unknown members
 * are ignored; nested values, escapes, and malformed input are rejected.
 */
inline bool parse_settings(const char *text, std::size_t length,
                           camera_tuning_t &out)
{
    namespace json = gateway_api::json;
    if (text == nullptr) return false;
    const char *cursor = text;
    const char *const end = text + length;
    std::uint32_t values[5]{};
    bool seen[5]{};
    static constexpr const char *kKeys[5] = {
        "profile", "gainCeiling", "maxExposureLines", "jpegQuality",
        "frameSizeMode"};

    json::skip_space(cursor, end);
    if (cursor >= end || *cursor != '{') return false;
    ++cursor;
    json::skip_space(cursor, end);
    if (cursor < end && *cursor == '}') return false;

    while (true) {
        const char *key = nullptr;
        std::size_t key_length = 0;
        json::skip_space(cursor, end);
        if (!json::read_string(cursor, end, key, key_length)) return false;
        json::skip_space(cursor, end);
        if (cursor >= end || *cursor != ':') return false;
        ++cursor;
        json::skip_space(cursor, end);
        if (cursor >= end) return false;

        int known = -1;
        for (int index = 0; index < 5; ++index) {
            if (json::key_is(key, key_length, kKeys[index])) known = index;
        }

        if (*cursor == '"') {
            const char *ignored = nullptr;
            std::size_t ignored_length = 0;
            if (!json::read_string(cursor, end, ignored, ignored_length)) {
                return false;
            }
            if (known >= 0) return false;  // must be numbers
        } else if (*cursor >= '0' && *cursor <= '9') {
            std::uint32_t value = 0;
            if (!json::read_unsigned(cursor, end, value)) return false;
            if (known >= 0) {
                if (seen[known]) return false;
                seen[known] = true;
                values[known] = value;
            }
        } else if (!json::skip_literal(cursor, end, "true") &&
                   !json::skip_literal(cursor, end, "false") &&
                   !json::skip_literal(cursor, end, "null")) {
            return false;  // negative numbers, objects, and arrays
        } else if (known >= 0) {
            return false;  // a literal where a number belongs
        }

        json::skip_space(cursor, end);
        if (cursor >= end) return false;
        if (*cursor == ',') {
            ++cursor;
            continue;
        }
        if (*cursor != '}') return false;
        ++cursor;
        break;
    }
    json::skip_space(cursor, end);
    if (cursor != end) return false;
    for (int index = 0; index < 4; ++index) {
        if (!seen[index]) return false;
    }
    if (values[0] > UINT8_MAX || values[1] > UINT16_MAX ||
        values[2] > UINT16_MAX || values[3] > UINT8_MAX ||
        (seen[4] && values[4] > kMaxFrameSizeMode)) {
        return false;
    }

    camera_tuning_t parsed{};
    parsed.profile = static_cast<std::uint8_t>(values[0]);
    parsed.gain_ceiling = static_cast<std::uint16_t>(values[1]);
    parsed.max_exposure_lines = static_cast<std::uint16_t>(values[2]);
    parsed.jpeg_quality = static_cast<std::uint8_t>(values[3]);
    parsed.frame_size_mode =
        seen[4] ? static_cast<std::uint8_t>(values[4]) : 0;
    if (!valid(parsed)) return false;
    out = parsed;
    return true;
}

/**
 * NVS blob layout, format 1 (7 bytes): format, profile, jpeg_quality,
 * gain_ceiling (little-endian), max_exposure_lines (little-endian).
 * Format 2 (8 bytes): appends frame_size_mode at byte 7. Explicit bytes keep
 * it independent of struct padding.
 */
constexpr std::uint8_t kBlobFormatV1 = 1;
constexpr std::size_t kBlobBytesV1 = 7;
constexpr std::uint8_t kBlobFormat = 2;
constexpr std::size_t kBlobBytes = 8;

inline void encode(const camera_tuning_t &tuning, std::uint8_t (&blob)[kBlobBytes])
{
    blob[0] = kBlobFormat;
    blob[1] = tuning.profile;
    blob[2] = tuning.jpeg_quality;
    blob[3] = static_cast<std::uint8_t>(tuning.gain_ceiling & 0xff);
    blob[4] = static_cast<std::uint8_t>(tuning.gain_ceiling >> 8);
    blob[5] = static_cast<std::uint8_t>(tuning.max_exposure_lines & 0xff);
    blob[6] = static_cast<std::uint8_t>(tuning.max_exposure_lines >> 8);
    blob[7] = tuning.frame_size_mode;
}

inline bool decode(const std::uint8_t *blob, std::size_t length,
                   camera_tuning_t &out)
{
    if (blob == nullptr) {
        return false;
    }
    camera_tuning_t decoded{};
    if (length == kBlobBytesV1 && blob[0] == kBlobFormatV1) {
        decoded.frame_size_mode = 0;
    } else if (length == kBlobBytes && blob[0] == kBlobFormat) {
        decoded.frame_size_mode = blob[7];
    } else {
        return false;
    }
    decoded.profile = blob[1];
    decoded.jpeg_quality = blob[2];
    decoded.gain_ceiling = static_cast<std::uint16_t>(blob[3] | (blob[4] << 8));
    decoded.max_exposure_lines =
        static_cast<std::uint16_t>(blob[5] | (blob[6] << 8));
    if (!valid(decoded)) return false;
    out = decoded;
    return true;
}

inline bool url_safe(const char *text)
{
    if (text == nullptr || *text == '\0') return false;
    for (; *text != '\0'; ++text) {
        const char value = *text;
        const bool safe = (value >= 'a' && value <= 'z') ||
                          (value >= 'A' && value <= 'Z') ||
                          (value >= '0' && value <= '9') || value == '-' ||
                          value == '_' || value == '.';
        if (!safe) return false;
    }
    return true;
}

/**
 * The settings endpoint, for example
 * "http://pi:8080/api/camera/settings?running=7&deviceId=front-door".
 * An unsafe device id is left out rather than escaped.
 */
inline bool settings_url(const char *events_url, std::uint32_t running_version,
                         const char *device_id, char *out, std::size_t out_size)
{
    if (!gateway_api::api_url(events_url, "/camera", "/settings", out, out_size)) {
        return false;
    }
    const std::size_t base_length = std::strlen(out);
    const bool include_id = url_safe(device_id);
    const int query_length = std::snprintf(
        out + base_length, out_size - base_length, "?running=%" PRIu32 "%s%s",
        running_version, include_id ? "&deviceId=" : "",
        include_id ? device_id : "");
    return query_length >= 0 &&
           static_cast<std::size_t>(query_length) < out_size - base_length;
}

}  // namespace doorbell::camera_tuning
