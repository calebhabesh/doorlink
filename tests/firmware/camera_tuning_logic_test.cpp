#include "camera_tuning_logic.hpp"

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <string>

namespace {

using namespace doorbell::camera_tuning;

int g_checks = 0;

void expect(bool condition, const char *description)
{
    ++g_checks;
    if (!condition) {
        std::cerr << "FAIL: " << description << '\n';
        std::exit(1);
    }
}

bool parse(const std::string &json, camera_tuning_t &out)
{
    return parse_settings(json.data(), json.size(), out);
}

camera_tuning_t tuning(std::uint8_t profile, std::uint16_t gain,
                       std::uint16_t exposure, std::uint8_t quality)
{
    camera_tuning_t value{};
    value.profile = profile;
    value.gain_ceiling = gain;
    value.max_exposure_lines = exposure;
    value.jpeg_quality = quality;
    return value;
}

void test_baseline_is_what_firmware_6_used()
{
    expect(kBaseline.profile == 0, "the baseline is profile 0");
    expect(kBaseline.gain_ceiling == 0x20, "the baseline caps gain at 2.0x");
    expect(kBaseline.max_exposure_lines == 0, "the baseline does not cap exposure");
    expect(kBaseline.jpeg_quality == 12, "the baseline JPEG quality is 12");
    expect(valid(kBaseline), "the baseline is itself valid");
}

void test_gateway_profiles_are_valid()
{
    // Mirrors gateway CameraProfile.ALL.
    expect(valid(tuning(1, 0x40, 584, 10)), "balanced is valid");
    expect(valid(tuning(2, 0x60, 438, 10)), "fast is valid");
    expect(valid(tuning(3, 0x80, 292, 10)), "sharp is valid");
    expect(valid(tuning(4, 0x60, 438, 8)), "fast-hq is valid");
}

void test_range_checks()
{
    expect(!valid(tuning(1, 0x0f, 0, 12)), "gain below 1x is rejected");
    expect(valid(tuning(1, 0x10, 0, 12)), "1x gain is accepted");
    expect(valid(tuning(1, 0x100, 0, 12)), "16x gain is accepted");
    expect(!valid(tuning(1, 0x101, 0, 12)), "gain above 16x is rejected");
    expect(!valid(tuning(1, 0x20, 72, 12)), "less than one flicker step is rejected");
    expect(valid(tuning(1, 0x20, 73, 12)), "one flicker step is accepted");
    expect(valid(tuning(1, 0x20, 1964, 12)), "the full frame is accepted");
    expect(!valid(tuning(1, 0x20, 1965, 12)), "more than the frame is rejected");
    expect(!valid(tuning(1, 0x20, 0, 5)), "JPEG quality 5 is rejected");
    expect(valid(tuning(1, 0x20, 0, 6)), "JPEG quality 6 is accepted");
    expect(valid(tuning(1, 0x20, 0, 20)), "JPEG quality 20 is accepted");
    expect(!valid(tuning(1, 0x20, 0, 21)), "JPEG quality 21 is rejected");
    expect(!valid(camera_tuning_t{}), "an all-zero (never stored) tuning is invalid");
}

void test_fallback()
{
    const camera_tuning_t good = tuning(3, 0x80, 292, 10);
    const camera_tuning_t bad = tuning(3, 0x80, 292, 2);
    expect(same(effective(&good), good), "valid stored settings are used");
    expect(same(effective(&bad), kBaseline), "invalid stored settings fall back");
    expect(same(effective(nullptr), kBaseline), "nothing stored falls back");
}

void test_settings_parse_gateway_output()
{
    camera_tuning_t out{};
    expect(parse("{\"profile\":2,\"name\":\"fast\",\"gainCeiling\":96,"
                 "\"maxExposureLines\":438,\"jpegQuality\":10}", out),
           "the gateway's exact output parses");
    expect(same(out, tuning(2, 96, 438, 10)), "all four values are read");

    expect(parse(" {\n \"jpegQuality\" : 12 , \"maxExposureLines\":0,"
                 "\"gainCeiling\":32,\"profile\":0,\"future\":true,\"x\":null}\r\n",
                 out),
           "order, whitespace, and unknown members do not matter");
    expect(same(out, kBaseline), "the baseline profile parses");
}

void test_settings_reject_bad_input()
{
    const camera_tuning_t before = tuning(1, 0x40, 584, 10);
    camera_tuning_t out = before;
    const char *bad[] = {
        "",
        "{}",
        "[]",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438}",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":2}",
        "{\"profile\":2,\"gainCeiling\":4096,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":256,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":70000,\"jpegQuality\":10}",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":266}",
        "{\"profile\":\"2\",\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":null,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":-2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":2.5,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":2,\"profile\":3,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10,\"n\":{}}",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10",
        "{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}x",
        "{\"na\\u006de\":\"x\",\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,\"jpegQuality\":10}",
    };
    for (const char *json : bad) {
        expect(!parse(json, out), json);
    }
    expect(same(out, before), "a rejected document leaves the output untouched");
    expect(!parse_settings(nullptr, 0, out), "a null body is rejected");
}

void test_blob_round_trip()
{
    std::uint8_t blob[kBlobBytes]{};
    const camera_tuning_t value = tuning(4, 0x60, 438, 8);
    encode(value, blob);
    camera_tuning_t decoded{};
    expect(decode(blob, sizeof(blob), decoded), "an encoded blob decodes");
    expect(same(decoded, value), "the round trip keeps every field");
    expect(blob[3] == 0x60 && blob[4] == 0x00 && blob[5] == (438 & 0xff) &&
               blob[6] == (438 >> 8),
           "16-bit fields are little-endian");

    expect(!decode(blob, sizeof(blob) - 1, decoded), "a short blob is rejected");
    std::uint8_t other_format[kBlobBytes];
    std::memcpy(other_format, blob, sizeof(blob));
    other_format[0] = 2;
    expect(!decode(other_format, sizeof(other_format), decoded),
           "an unknown format is rejected");
    std::uint8_t invalid[kBlobBytes];
    std::memcpy(invalid, blob, sizeof(blob));
    invalid[2] = 1;  // JPEG quality 1
    expect(!decode(invalid, sizeof(invalid), decoded),
           "a blob with invalid settings is rejected");
    expect(!decode(nullptr, kBlobBytes, decoded), "a null blob is rejected");
}

void test_settings_url()
{
    char url[160];
    expect(settings_url("http://pi:8080/api/events", 7, "front-door", url, sizeof(url)),
           "the settings URL builds");
    expect(std::strcmp(url, "http://pi:8080/api/camera/settings?running=7&deviceId=front-door") == 0,
           "the settings URL replaces /events and adds the query");
    expect(settings_url("http://pi:8080/api/events/", 7, "front door", url, sizeof(url)),
           "an unsafe device id still builds a URL");
    expect(std::strcmp(url, "http://pi:8080/api/camera/settings?running=7") == 0,
           "an unsafe device id is left out");
    expect(!settings_url("http://pi:8080/api", 7, "front-door", url, sizeof(url)),
           "a URL without /events is rejected");
    char tiny[40];
    expect(!settings_url("http://pi:8080/api/events", 7, "front-door", tiny, sizeof(tiny)),
           "a URL that does not fit is rejected");
}

}  // namespace

int main()
{
    test_baseline_is_what_firmware_6_used();
    test_gateway_profiles_are_valid();
    test_range_checks();
    test_fallback();
    test_settings_parse_gateway_output();
    test_settings_reject_bad_input();
    test_blob_round_trip();
    test_settings_url();
    std::cout << "camera tuning logic: " << g_checks << " checks passed\n";
    return 0;
}
