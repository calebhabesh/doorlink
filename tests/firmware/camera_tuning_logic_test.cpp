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
                       std::uint16_t exposure, std::uint8_t quality,
                       std::uint8_t frame_size_mode = 0)
{
    camera_tuning_t value{};
    value.profile = profile;
    value.gain_ceiling = gain;
    value.max_exposure_lines = exposure;
    value.jpeg_quality = quality;
    value.frame_size_mode = frame_size_mode;
    return value;
}

void test_baseline_is_what_firmware_6_used()
{
    expect(kBaseline.profile == 0, "the baseline is profile 0");
    expect(kBaseline.gain_ceiling == 0x20, "the baseline caps gain at 2.0x");
    expect(kBaseline.max_exposure_lines == 0, "the baseline does not cap exposure");
    expect(kBaseline.jpeg_quality == 12, "the baseline JPEG quality is 12");
    expect(kBaseline.frame_size_mode == 0, "the baseline uses QXGA (mode 0)");
    expect(valid(kBaseline), "the baseline is itself valid");
}

void test_gateway_profiles_are_valid()
{
    // Mirrors gateway CameraProfile.ALL.
    expect(valid(tuning(1, 0x40, 584, 10)), "balanced is valid");
    expect(valid(tuning(2, 0x60, 438, 10)), "fast is valid");
    expect(valid(tuning(3, 0x80, 292, 10)), "sharp is valid");
    expect(valid(tuning(4, 0x60, 438, 8)), "fast-hq is valid");
    expect(valid(tuning(5, 0x60, 316, 10, 1)), "xga-fast is valid");
    expect(valid(tuning(6, 0x40, 584, 12)), "balanced-small is valid");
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
    expect(valid(tuning(1, 0x20, 0, 12, 0)), "frameSizeMode 0 (QXGA) is accepted");
    expect(valid(tuning(1, 0x20, 0, 12, 1)), "frameSizeMode 1 (XGA) is accepted");
    expect(!valid(tuning(1, 0x20, 0, 12, 2)), "frameSizeMode 2 is rejected");
    expect(!valid(camera_tuning_t{}), "an all-zero (never stored) tuning is invalid");

    const camera_tuning_t qxga = tuning(5, 0x60, 316, 10, 0);
    const camera_tuning_t xga = tuning(5, 0x60, 316, 10, 1);
    expect(!same(qxga, xga), "same() distinguishes frame_size_mode");
    expect(same(xga, tuning(5, 0x60, 316, 10, 1)),
           "same() matches identical frame_size_mode");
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

    expect(parse("{\"profile\":2,\"gainCeiling\":96,\"maxExposureLines\":438,"
                 "\"jpegQuality\":10,\"frameSizeMode\":0}",
                 out),
           "explicit frameSizeMode 0 parses");
    expect(same(out, tuning(2, 96, 438, 10, 0)),
           "explicit frameSizeMode 0 sets QXGA");

    expect(parse("{\"profile\":5,\"name\":\"xga-fast\",\"gainCeiling\":96,"
                 "\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":1}",
                 out),
           "explicit frameSizeMode 1 parses");
    expect(same(out, tuning(5, 96, 316, 10, 1)),
           "explicit frameSizeMode 1 sets XGA");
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
        "{\"profile\":5,\"gainCeiling\":96,\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":2}",
        "{\"profile\":5,\"gainCeiling\":96,\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":-1}",
        "{\"profile\":5,\"gainCeiling\":96,\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":\"1\"}",
        "{\"profile\":5,\"gainCeiling\":96,\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":true}",
        "{\"profile\":5,\"gainCeiling\":96,\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":null}",
        "{\"profile\":5,\"gainCeiling\":96,\"maxExposureLines\":316,\"jpegQuality\":10,\"frameSizeMode\":0,\"frameSizeMode\":1}",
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
    const camera_tuning_t value_qxga = tuning(4, 0x60, 438, 8, 0);
    encode(value_qxga, blob);
    camera_tuning_t decoded{};
    expect(decode(blob, sizeof(blob), decoded), "an encoded v2 QXGA blob decodes");
    expect(same(decoded, value_qxga), "the QXGA round trip keeps every field");
    expect(blob[0] == kBlobFormat && blob[3] == 0x60 && blob[4] == 0x00 &&
               blob[5] == (438 & 0xff) && blob[6] == (438 >> 8) && blob[7] == 0,
           "v2 blob writes format 2, little-endian 16-bit fields, and frame_size_mode");

    const camera_tuning_t value_xga = tuning(5, 0x60, 316, 10, 1);
    encode(value_xga, blob);
    expect(decode(blob, sizeof(blob), decoded), "an encoded v2 XGA blob decodes");
    expect(same(decoded, value_xga), "the XGA round trip keeps every field");
    expect(blob[7] == 1, "v2 blob stores frame_size_mode 1 at byte 7");

    // Backward-compatible format 1 (7-byte v7 blob) decodes with frame_size_mode = 0.
    const std::uint8_t v1_blob[kBlobBytesV1] = {
        kBlobFormatV1, 2, 10, 0x60, 0x00, static_cast<std::uint8_t>(438 & 0xff),
        static_cast<std::uint8_t>(438 >> 8)};
    expect(decode(v1_blob, sizeof(v1_blob), decoded),
           "a v1 7-byte blob decodes for backward compatibility");
    expect(same(decoded, tuning(2, 0x60, 438, 10, 0)),
           "a v1 7-byte blob defaults frame_size_mode to 0");

    expect(!decode(blob, sizeof(blob) - 1, decoded),
           "a v2 format blob with length 7 is rejected");
    expect(!decode(blob, 6, decoded), "a 6-byte blob is rejected");
    std::uint8_t v2_too_long[kBlobBytes + 1]{};
    std::memcpy(v2_too_long, blob, sizeof(blob));
    expect(!decode(v2_too_long, sizeof(v2_too_long), decoded),
           "a 9-byte blob is rejected");

    std::uint8_t v1_wrong_len[kBlobBytes]{};
    std::memcpy(v1_wrong_len, v1_blob, sizeof(v1_blob));
    expect(!decode(v1_wrong_len, sizeof(v1_wrong_len), decoded),
           "a v1 format blob with length 8 is rejected");

    std::uint8_t other_format[kBlobBytes];
    std::memcpy(other_format, blob, sizeof(blob));
    other_format[0] = 3;
    expect(!decode(other_format, sizeof(other_format), decoded),
           "unknown format 3 is rejected");
    other_format[0] = 0;
    expect(!decode(other_format, sizeof(other_format), decoded),
           "unknown format 0 is rejected");

    std::uint8_t invalid_mode[kBlobBytes];
    std::memcpy(invalid_mode, blob, sizeof(blob));
    invalid_mode[7] = 2;
    expect(!decode(invalid_mode, sizeof(invalid_mode), decoded),
           "a v2 blob with frame_size_mode > 1 is rejected");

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
