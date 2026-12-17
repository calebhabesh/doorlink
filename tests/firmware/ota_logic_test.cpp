#include "ota_logic.hpp"

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <string>
#include <vector>

namespace {

using namespace doorbell::ota;

int g_checks = 0;

void expect(bool condition, const char *description)
{
    ++g_checks;
    if (!condition) {
        std::cerr << "FAIL: " << description << '\n';
        std::exit(1);
    }
}

constexpr std::size_t kSlot = 4 * 1024 * 1024;
constexpr std::uint32_t kGoodBattery = 3600;

bool parse(const std::string &json, Manifest &out)
{
    return parse_manifest(json.data(), json.size(), out);
}

void test_versions_are_plain_integers()
{
    expect(parse_version("1") == 1, "a single digit parses");
    expect(parse_version("42") == 42, "several digits parse");
    expect(parse_version("4294967295") == 4294967295U, "the largest uint32 parses");
    expect(parse_version("4294967296") == 0, "overflow counts as unnumbered");
    expect(parse_version("pcb-rev-c-ordered-2026-07-26-42") == 0,
           "the pre-OTA git-describe version counts as 0");
    expect(parse_version("2-dirty") == 0, "a suffix makes it unnumbered");
    expect(parse_version(" 2") == 0, "whitespace makes it unnumbered");
    expect(parse_version("") == 0, "empty is unnumbered");
    expect(parse_version(nullptr) == 0, "null is unnumbered");
}

void test_manifest_parses_gateway_output()
{
    Manifest manifest{};
    expect(parse(R"({"version":2,"size":1712345,"url":"/api/firmware/images/2"})", manifest),
           "the gateway's manifest parses");
    expect(manifest.version == 2 && manifest.size == 1712345, "fields are read");

    expect(parse(" {\n  \"size\" : 10 ,\n \"version\": 7, \"sha256\": \"ab\", \"signed\": true, \"note\": null }\n",
                 manifest),
           "whitespace, member order and unknown members are accepted");
    expect(manifest.version == 7 && manifest.size == 10, "reordered fields are read");
}

void test_manifest_rejects_malformed_input()
{
    Manifest manifest{3, 3};
    const std::vector<std::string> bad = {
        "",
        "{}",
        "[]",
        R"({"version":2})",
        R"({"size":2})",
        R"({"version":0,"size":5})",
        R"({"version":2,"size":0})",
        R"({"version":-2,"size":5})",
        R"({"version":2.5,"size":5})",
        R"({"version":2e3,"size":5})",
        R"({"version":"2","size":5})",
        R"({"version":2,"size":5,"version":3})",
        R"({"version":2,"size":4294967296})",
        R"({"version":2,"size":5,"extra":{"nested":1}})",
        R"({"version":2,"size":5,"extra":[1]})",
        R"({"version":2,"size":5,"url":"a\"b"})",
        R"({"version":2,"size":5,})",
        R"({"version":2 "size":5})",
        R"({"version":2,"size":5})" " trailing",
        R"({"version":2,"size":5)",
        R"({"version":2,"size":5,"url":"unterminated)",
    };
    for (const std::string &json : bad) {
        if (parse(json, manifest)) {
            std::cerr << "accepted: " << json << '\n';
            expect(false, "malformed manifest is rejected");
        }
        ++g_checks;
    }
    expect(manifest.version == 3 && manifest.size == 3,
           "a rejected manifest leaves the output untouched");

    const char truncated[] = R"({"version":2,"size":5})";
    expect(!parse_manifest(truncated, sizeof(truncated) - 2, manifest),
           "the length bounds parsing, not the NUL");
    expect(!parse_manifest(nullptr, 0, manifest), "null input is rejected");
}

void test_update_decisions()
{
    const Manifest offer{5, 1700000};
    expect(decide_update(4, offer, 0, 0, kGoodBattery, kSlot) == UpdateDecision::Install,
           "a newer image that fits installs");
    expect(decide_update(0, offer, 0, 0, kGoodBattery, kSlot) == UpdateDecision::Install,
           "a numbered image replaces the pre-OTA build");
    expect(decide_update(4, Manifest{}, 0, 0, kGoodBattery, kSlot) ==
               UpdateDecision::NothingOffered,
           "no manifest means nothing to do");
    expect(decide_update(5, offer, 0, 0, kGoodBattery, kSlot) == UpdateDecision::NotNewer,
           "the same version is not reinstalled");
    expect(decide_update(6, offer, 0, 0, kGoodBattery, kSlot) == UpdateDecision::NotNewer,
           "an older version is never installed");
    expect(decide_update(4, offer, 5, 0, kGoodBattery, kSlot) ==
               UpdateDecision::PreviouslyRolledBack,
           "a version that rolled back is not fetched again");
    expect(decide_update(4, Manifest{6, 1700000}, 5, 0, kGoodBattery, kSlot) ==
               UpdateDecision::Install,
           "a different version after a rollback installs");
    expect(decide_update(4, Manifest{5, kSlot + 1}, 0, 0, kGoodBattery, kSlot) ==
               UpdateDecision::TooLarge,
           "an image bigger than the slot is refused");
    expect(decide_update(4, Manifest{5, kSlot}, 0, 0, kGoodBattery, kSlot) ==
               UpdateDecision::Install,
           "an image exactly the slot size fits");
    expect(decide_update(4, offer, 0, 0, 0, kSlot) == UpdateDecision::BatteryUnknown,
           "a failed battery reading skips the update");
    expect(decide_update(4, offer, 0, 0, kMinUpdateBatteryMillivolts - 1, kSlot) ==
               UpdateDecision::BatteryLow,
           "below 3.5 V skips the update");
    expect(decide_update(4, offer, 0, 0, kMinUpdateBatteryMillivolts, kSlot) ==
               UpdateDecision::Install,
           "exactly 3.5 V is enough");
    expect(decide_update(4, offer, 0, kMaxInstallAttempts - 1, kGoodBattery, kSlot) ==
               UpdateDecision::Install,
           "one failed attempt is retried");
    expect(decide_update(4, offer, 0, kMaxInstallAttempts, kGoodBattery, kSlot) ==
               UpdateDecision::RepeatedlyFailed,
           "an offer that keeps failing is not fetched again before a reset");
    expect(decide_update(5, offer, 0, 0, 100, kSlot) == UpdateDecision::NotNewer,
           "battery is not blamed when there is nothing to install");
}

std::vector<std::uint8_t> image_prefix(const char *version, std::uint32_t magic = kAppDescMagic)
{
    std::vector<std::uint8_t> prefix(kImageVersionPrefixBytes + 8, 0);
    prefix[0] = kImageMagic;
    for (int byte = 0; byte < 4; ++byte) {
        prefix[kAppDescOffset + byte] = static_cast<std::uint8_t>(magic >> (8 * byte));
    }
    std::memcpy(prefix.data() + kAppDescOffset + kAppDescVersionOffset, version,
                std::strlen(version));
    return prefix;
}

void test_image_version_reads_the_app_description()
{
    std::uint32_t version = 0;
    auto prefix = image_prefix("12");
    expect(image_version(prefix.data(), prefix.size(), version) && version == 12,
           "the version is read from the app description");

    auto full = image_prefix("1234567890123456789012345678901");
    expect(!image_version(full.data(), full.size(), version),
           "a 31-digit version overflows and is refused");

    auto described = image_prefix("pcb-rev-c-ordered-2026-07-26-42");
    expect(!image_version(described.data(), described.size(), version),
           "an unnumbered image is refused");

    auto wrong_magic = image_prefix("12", 0x12345678);
    expect(!image_version(wrong_magic.data(), wrong_magic.size(), version),
           "a missing app description is refused");

    auto not_image = image_prefix("12");
    not_image[0] = 0x00;
    expect(!image_version(not_image.data(), not_image.size(), version),
           "a non-image is refused");

    expect(!image_version(prefix.data(), kImageVersionPrefixBytes - 1, version),
           "too few bytes are refused");
}

void test_firmware_urls_come_from_the_events_url()
{
    char url[96];
    expect(firmware_url("http://192.168.1.10:8080/api/events", "/manifest", url, sizeof(url)) &&
               std::strcmp(url, "http://192.168.1.10:8080/api/firmware/manifest") == 0,
           "the manifest URL replaces /events with /firmware");
    expect(firmware_url("http://pi:8080/api/events/", "/report", url, sizeof(url)) &&
               std::strcmp(url, "http://pi:8080/api/firmware/report") == 0,
           "a trailing slash is ignored");
    expect(!firmware_url("http://pi:8080/api/uploads", "/manifest", url, sizeof(url)),
           "a URL not ending in /events is refused");
    expect(!firmware_url("/events", "/manifest", url, sizeof(url)),
           "a bare /events has no base");

    char small[24];
    expect(!firmware_url("http://pi:8080/api/events", "/manifest", small, sizeof(small)),
           "a result that does not fit is refused");
    char exact[sizeof("http://pi/api/firmware/m")];
    expect(firmware_url("http://pi/api/events", "/m", exact, sizeof(exact)) &&
               std::strcmp(exact, "http://pi/api/firmware/m") == 0,
           "a result that exactly fits is accepted");
}

void test_self_test_detail_is_what_the_gateway_accepts()
{
    char detail[64];
    expect(std::strcmp(self_test_detail(detail, false, 1820, 0x0563, 0x0400, 0x0699),
                       "self_test_passed:cam_1820ms:awb_0563_0400_0699") == 0,
           "the detail matches the string FirmwareControllerTest posts");
    const std::string longest =
        self_test_detail(detail, true, 4294967295U, 0xffff, 0xffff, 0xffff);
    expect(longest == "self_test_passed:cam_retry_4294967295ms:awb_ffff_ffff_ffff",
           "the longest detail is not cut off");
    expect(longest.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789_:") ==
               std::string::npos,
           "the detail uses only characters the gateway accepts");
}

}  // namespace

int main()
{
    test_versions_are_plain_integers();
    test_manifest_parses_gateway_output();
    test_manifest_rejects_malformed_input();
    test_update_decisions();
    test_image_version_reads_the_app_description();
    test_firmware_urls_come_from_the_events_url();
    test_self_test_detail_is_what_the_gateway_accepts();
    std::cout << "ota logic: " << g_checks << " checks passed\n";
    return 0;
}
