#pragma once

/*
 * Decides whether the OV5640's automatic white balance has settled, so a photo
 * is not kept while it is still uncorrected (which looks green). Free of
 * ESP-IDF headers: tests/firmware/camera_white_balance_test.cpp runs it on a PC.
 */

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Live gains from 0x3400-0x3405, 0x400 = 1.0x. All zero if they were not read. */
typedef struct {
    uint16_t red;
    uint16_t green;
    uint16_t blue;
} camera_awb_gains_t;

/* Extra frames to wait for, about 224 ms each at QXGA, before keeping the photo anyway. */
#define CAMERA_AWB_MAX_EXTRA_FRAMES 3U
/* Never start waiting for another frame with less time than this left. */
#define CAMERA_AWB_MIN_REMAINING_MS 900U

static inline uint32_t camera_awb_difference(uint32_t a, uint32_t b)
{
    return a > b ? a - b : b - a;
}

static inline bool camera_awb_gains_read(const camera_awb_gains_t *gains)
{
    return gains->red != 0U && gains->green != 0U && gains->blue != 0U;
}

/* True if red and blue are both within 1/16 of green: no correction applied. */
static inline bool camera_awb_uncorrected(const camera_awb_gains_t *gains)
{
    return camera_awb_difference(gains->red, gains->green) * 16U <= gains->green &&
           camera_awb_difference(gains->blue, gains->green) * 16U <= gains->green;
}

/*
 * Settled means a correction is applied and red/green and blue/green each
 * moved by at most 1/16 since the previous reading.
 */
static inline bool camera_awb_settled(const camera_awb_gains_t *previous,
                                      const camera_awb_gains_t *current)
{
    if (!camera_awb_gains_read(previous) || !camera_awb_gains_read(current) ||
        camera_awb_uncorrected(current)) {
        return false;
    }
    const uint32_t red_before = (uint32_t)previous->red * current->green;
    const uint32_t red_now = (uint32_t)current->red * previous->green;
    const uint32_t blue_before = (uint32_t)previous->blue * current->green;
    const uint32_t blue_now = (uint32_t)current->blue * previous->green;
    return camera_awb_difference(red_now, red_before) <= red_before / 16U &&
           camera_awb_difference(blue_now, blue_before) <= blue_before / 16U;
}

/*
 * True if it is worth giving up this frame for a later one. Gains that could
 * not be read never cost a photo its time.
 */
static inline bool camera_awb_should_wait(const camera_awb_gains_t *previous,
                                          const camera_awb_gains_t *current,
                                          uint32_t extra_frames,
                                          uint32_t remaining_ms)
{
    return camera_awb_gains_read(current) &&
           !camera_awb_settled(previous, current) &&
           extra_frames < CAMERA_AWB_MAX_EXTRA_FRAMES &&
           remaining_ms >= CAMERA_AWB_MIN_REMAINING_MS;
}

#ifdef __cplusplus
}
#endif
