#pragma once

#include <cstddef>
#include <cstdint>

#include "camera_capture.h"
#include "camera_tuning.h"
#include "esp_err.h"

namespace doorbell {

class CapturedImage final {
public:
    CapturedImage() = default;
    ~CapturedImage();

    CapturedImage(const CapturedImage &) = delete;
    CapturedImage &operator=(const CapturedImage &) = delete;
    CapturedImage(CapturedImage &&) = delete;
    CapturedImage &operator=(CapturedImage &&) = delete;

    const std::uint8_t *data() const { return image_.data; }
    std::size_t size() const { return image_.size; }
    std::uint16_t width() const { return image_.width; }
    std::uint16_t height() const { return image_.height; }
    /** The settings this photo was taken with. */
    const camera_photo_settings_t &settings() const { return image_.settings; }
    /** Capture stage timings and fallback/resolution flags. */
    const camera_capture_timing_t &timing() const { return image_.timing; }
    bool valid() const { return image_.data != nullptr && image_.size != 0; }
    void reset();

private:
    friend class CameraService;
    camera_owned_jpeg_t image_{};
};

class CameraService final {
public:
    /** Captures with the stored settings (the baseline if none are valid). */
    esp_err_t capture(CapturedImage &image, int timeout_ms = 4000) const;

    /**
     * Stores the gateway's settings for the next photo, in NVS and in RTC
     * memory. Invalid settings are refused; unchanged ones are not rewritten.
     */
    esp_err_t store_tuning(const camera_tuning_t &tuning) const;
};

}  // namespace doorbell
