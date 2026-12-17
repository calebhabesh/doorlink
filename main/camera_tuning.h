#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/*
 * OV5640 settings for one photo, chosen by the gateway at the end of a visit
 * and used on the next press. camera_tuning_logic.hpp validates them; the
 * capture code trusts what it is given.
 */
typedef struct {
    uint8_t profile;             /* gateway profile number, 0 = baseline */
    uint8_t jpeg_quality;        /* esp32-camera quality, lower is better */
    uint16_t gain_ceiling;       /* automatic gain ceiling, 16 = 1.0x */
    uint16_t max_exposure_lines; /* automatic exposure cap, 0 = frame limit */
    uint8_t frame_size_mode;     /* 0 = QXGA (2048x1536), 1 = XGA binned (1024x768) */
} camera_tuning_t;

/*
 * What firmware 6 and earlier always used, and the fallback when nothing valid
 * is stored: 2.0x gain, exposure up to the full frame, JPEG quality 12, QXGA.
 * Field order: profile, jpeg_quality, gain_ceiling, max_exposure_lines,
 * frame_size_mode.
 */
#define CAMERA_TUNING_BASELINE {0, 12, 0x0020, 0, 0}

/* The settings a photo was taken with, sent with its upload. */
typedef struct {
    camera_tuning_t tuning;
    /* Exposure and gain read from the sensor right after the photo's frame. */
    bool sensor_values_valid;
    uint16_t exposure_lines;
    uint16_t gain_x16;
} camera_photo_settings_t;

#ifdef __cplusplus
}
#endif
