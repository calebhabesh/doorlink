#include "wifi_connect_detail.h"

#include <cstdio>
#include <cstring>
#include <string>

namespace {

int checks = 0;
int failures = 0;

void check(bool ok, const char *what)
{
    ++checks;
    if (!ok) {
        ++failures;
        std::fprintf(stderr, "FAILED: %s\n", what);
    }
}

std::string format(const wifi_connect_detail_t &detail, bool expected = true)
{
    char text[WIFI_CONNECT_DETAIL_SIZE];
    check(wifi_connect_detail_format(&detail, text, sizeof(text)) == expected,
          "format result");
    return text;
}

// The gateway drops a detail with any other character (WIFI_DETAIL_PATTERN).
bool gateway_accepts(const std::string &text)
{
    return !text.empty() && text.size() <= 96 &&
           text.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789_=,-") ==
               std::string::npos;
}

}  // namespace

int main()
{
    wifi_connect_detail_t detail{};
    check(format(detail, false).empty(), "not connected says nothing");

    detail.connected = true;
    const uint8_t used[6] = {1, 2, 3, 4, 0xa1, 0xb2};
    std::memcpy(detail.ap_bssid, used, sizeof(used));
    detail.ap_rssi_dbm = -58;
    check(format(detail) == "ap=a1b2,rssi=-58,fails=0", "quick reconnect worked");

    detail.failed_attempts = 1;
    detail.quick_failed = true;
    const uint8_t tried[6] = {6, 5, 4, 3, 0xc3, 0xd4};
    std::memcpy(detail.quick_bssid, tried, sizeof(tried));
    detail.quick_reason = 2;
    detail.quick_rssi_dbm = -71;
    detail.quick_failed_after_ms = 312;
    check(format(detail) ==
              "ap=a1b2,rssi=-58,fails=1,tried=c3d4,reason=2,tried_rssi=-71,after=312",
          "quick reconnect failed");
    check(gateway_accepts(format(detail)), "gateway accepts a failure");

    detail.ap_rssi_dbm = -128;
    detail.quick_rssi_dbm = -128;
    detail.failed_attempts = 255;
    detail.quick_reason = 255;
    detail.quick_failed_after_ms = UINT32_MAX;
    const std::string longest = format(detail);
    check(longest ==
              "ap=a1b2,rssi=-128,fails=255,tried=c3d4,reason=255,tried_rssi=-128,after=99999",
          "longest text fits");
    check(gateway_accepts(longest), "gateway accepts the longest text");

    char small[40];
    check(!wifi_connect_detail_format(&detail, small, sizeof(small)) &&
              small[0] == '\0',
          "no room leaves an empty string, not a cut one");
    check(!wifi_connect_detail_format(nullptr, small, sizeof(small)),
          "null detail");

    if (failures != 0) {
        std::fprintf(stderr, "%d of %d checks failed\n", failures, checks);
        return 1;
    }
    std::printf("wifi connect detail: %d checks passed\n", checks);
    return 0;
}
