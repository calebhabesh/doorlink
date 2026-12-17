#pragma once

/*
 * Describes how one Wi-Fi connection went, to explain why the quick reconnect
 * to the remembered access point sometimes fails. Free of ESP-IDF headers:
 * tests/firmware/wifi_connect_detail_test.cpp runs it on a PC.
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The longest text is 77 characters. The gateway stores up to 96. */
#define WIFI_CONNECT_DETAIL_SIZE 80U

typedef struct {
    bool connected;
    uint8_t ap_bssid[6];
    int8_t ap_rssi_dbm;
    /* Every failed attempt of this connection, the quick one included. */
    uint8_t failed_attempts;
    bool quick_failed;
    uint8_t quick_bssid[6];
    uint8_t quick_reason; /* wifi_err_reason_t */
    int8_t quick_rssi_dbm;
    uint32_t quick_failed_after_ms;
} wifi_connect_detail_t;

/*
 * Writes e.g. "ap=6470,rssi=-58,fails=0", or after a failed quick reconnect
 * "ap=2451,rssi=-58,fails=1,tried=6470,reason=2,tried_rssi=-71,after=312".
 * Access points are named by the last two bytes of their address. Returns
 * false and leaves an empty string if there is nothing to say or no room.
 */
static inline bool wifi_connect_detail_format(const wifi_connect_detail_t *detail,
                                              char *out, size_t out_size)
{
    if (out == NULL || out_size == 0U) {
        return false;
    }
    out[0] = '\0';
    if (detail == NULL || !detail->connected) {
        return false;
    }
    int written = snprintf(out, out_size, "ap=%02x%02x,rssi=%d,fails=%u",
                           detail->ap_bssid[4], detail->ap_bssid[5],
                           (int)detail->ap_rssi_dbm,
                           (unsigned)detail->failed_attempts);
    if (written > 0 && (size_t)written < out_size && detail->quick_failed) {
        const size_t used = (size_t)written;
        const int more = snprintf(
            out + used, out_size - used,
            ",tried=%02x%02x,reason=%u,tried_rssi=%d,after=%lu",
            detail->quick_bssid[4], detail->quick_bssid[5],
            (unsigned)detail->quick_reason, (int)detail->quick_rssi_dbm,
            (unsigned long)(detail->quick_failed_after_ms > 99999U
                                ? 99999U
                                : detail->quick_failed_after_ms));
        written = more < 0 ? more : written + more;
    }
    if (written < 0 || (size_t)written >= out_size) {
        out[0] = '\0';
        return false;
    }
    return true;
}

#ifdef __cplusplus
}
#endif
