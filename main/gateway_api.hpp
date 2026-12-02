#pragma once

// Small pieces shared by the firmware's gateway requests: reading the flat
// JSON objects the gateway returns and building endpoint URLs. Host tests
// compile this on a PC, so keep it free of ESP-IDF headers.

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace doorbell::gateway_api {

namespace json {

constexpr bool is_space(char value)
{
    return value == ' ' || value == '\t' || value == '\n' || value == '\r';
}

inline void skip_space(const char *&cursor, const char *end)
{
    while (cursor < end && is_space(*cursor)) ++cursor;
}

// Reads a JSON string without escapes. The gateway's flat objects have no
// reason to contain any, so a backslash rejects the whole document.
inline bool read_string(const char *&cursor, const char *end,
                        const char *&start, std::size_t &length)
{
    if (cursor >= end || *cursor != '"') return false;
    ++cursor;
    start = cursor;
    while (cursor < end && *cursor != '"') {
        if (*cursor == '\\' || static_cast<unsigned char>(*cursor) < 0x20) {
            return false;
        }
        ++cursor;
    }
    if (cursor >= end) return false;
    length = static_cast<std::size_t>(cursor - start);
    ++cursor;
    return true;
}

inline bool read_unsigned(const char *&cursor, const char *end,
                          std::uint32_t &value)
{
    if (cursor >= end || *cursor < '0' || *cursor > '9') return false;
    std::uint64_t parsed = 0;
    while (cursor < end && *cursor >= '0' && *cursor <= '9') {
        parsed = parsed * 10 + static_cast<std::uint64_t>(*cursor - '0');
        if (parsed > UINT32_MAX) return false;
        ++cursor;
    }
    // Fractions and exponents are never valid in these documents.
    if (cursor < end && (*cursor == '.' || *cursor == 'e' || *cursor == 'E')) {
        return false;
    }
    value = static_cast<std::uint32_t>(parsed);
    return true;
}

inline bool skip_literal(const char *&cursor, const char *end,
                         const char *literal)
{
    const std::size_t length = std::strlen(literal);
    if (static_cast<std::size_t>(end - cursor) < length ||
        std::memcmp(cursor, literal, length) != 0) {
        return false;
    }
    cursor += length;
    return true;
}

inline bool key_is(const char *start, std::size_t length, const char *key)
{
    return std::strlen(key) == length && std::memcmp(start, key, length) == 0;
}

}  // namespace json

/**
 * Builds a gateway endpoint URL from GATEWAY_API_URL, which ends in
 * "/api/events". For example "http://pi:8080/api/events", "/firmware" and
 * "/manifest" give "http://pi:8080/api/firmware/manifest". Returns false if
 * the configured URL does not have that shape or the result does not fit.
 */
inline bool api_url(const char *events_url, const char *section,
                    const char *suffix, char *out, std::size_t out_size)
{
    constexpr const char *kEventsPath = "/events";
    if (events_url == nullptr || section == nullptr || suffix == nullptr ||
        out == nullptr || out_size == 0) {
        return false;
    }
    std::size_t base_length = std::strlen(events_url);
    while (base_length > 0 && events_url[base_length - 1] == '/') --base_length;
    const std::size_t events_length = std::strlen(kEventsPath);
    if (base_length <= events_length ||
        std::memcmp(events_url + base_length - events_length, kEventsPath,
                    events_length) != 0) {
        return false;
    }
    base_length -= events_length;

    const std::size_t section_length = std::strlen(section);
    const std::size_t suffix_length = std::strlen(suffix);
    const std::size_t total = base_length + section_length + suffix_length;
    if (total + 1 > out_size) return false;
    std::memcpy(out, events_url, base_length);
    std::memcpy(out + base_length, section, section_length);
    std::memcpy(out + base_length + section_length, suffix, suffix_length);
    out[total] = '\0';
    return true;
}

}  // namespace doorbell::gateway_api
