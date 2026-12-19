package com.smartdoorbell.gateway.service.camera;

import java.util.List;
import java.util.Optional;

/**
 * One set of OV5640 settings the doorbell can be told to use for its next
 * photo. The firmware validates every value again and falls back to its own
 * built-in copy of profile 0 when a stored profile is missing or invalid.
 *
 * <p>Profile numbers are recorded with each photo ({@code events.camera_profile}),
 * so a number must never be redefined: add a new number instead.
 *
 * @param gainCeilingX16   automatic gain ceiling in sensor units, 16 = 1.0x
 * @param maxExposureLines longest automatic exposure in sensor lines (one line
 *                         is about 113.8 us at the QXGA timing), 0 = no cap
 *                         beyond the frame length. Caps are whole multiples of
 *                         the 73-line (8.3 ms) 60 Hz flicker step.
 * @param jpegQuality      esp32-camera JPEG quality, lower is better and larger
 * @param frameSizeMode    0 = QXGA (2048x1536), 1 = XGA (1024x768, 2x2 binned)
 */
public record CameraProfile(int number, String name, int gainCeilingX16,
                            int maxExposureLines, int jpegQuality,
                            int frameSizeMode) {

    public CameraProfile(int number, String name, int gainCeilingX16,
                         int maxExposureLines, int jpegQuality) {
        this(number, name, gainCeilingX16, maxExposureLines, jpegQuality, 0);
    }

    /** What firmware v6 and earlier always used; also v7's built-in fallback. */
    public static final CameraProfile BASELINE =
            new CameraProfile(0, "baseline", 0x20, 0, 12);

    public static final List<CameraProfile> ALL = List.of(
            BASELINE,
            new CameraProfile(1, "balanced", 0x40, 584, 10),
            new CameraProfile(2, "fast", 0x60, 438, 10),
            new CameraProfile(3, "sharp", 0x80, 292, 10),
            new CameraProfile(4, "fast-hq", 0x60, 438, 8),
            new CameraProfile(5, "xga-fast", 0x60, 316, 10, 1),
            // Balanced with the baseline's compression, for a faster upload.
            new CameraProfile(6, "balanced-small", 0x40, 584, 12));

    /** The profiles "rotate" cycles through, one per visit (1 to 4 only). */
    public static final List<CameraProfile> ROTATION = ALL.subList(1, 5);

    public static Optional<CameraProfile> byName(String name) {
        return ALL.stream().filter(profile -> profile.name().equals(name)).findFirst();
    }

    public static Optional<CameraProfile> byNumber(int number) {
        return ALL.stream().filter(profile -> profile.number() == number).findFirst();
    }
}
