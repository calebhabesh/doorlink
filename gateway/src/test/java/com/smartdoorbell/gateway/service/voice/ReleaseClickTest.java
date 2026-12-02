package com.smartdoorbell.gateway.service.voice;

import org.junit.jupiter.api.Test;

import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.RATE;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.plus;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.samples;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.sine;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.speech;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.whiteNoise;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseClickTest {

    @Test
    void leavesAClipWithoutAClickAlone() {
        double[] clip = plus(speech(3, -20), whiteNoise(3, -60, 1));
        double[] before = clip.clone();

        int end = ReleaseClick.fadeOut(clip, 0, clip.length, RATE);

        assertEquals(clip.length, end);
        assertArrayEquals(before, clip);
    }

    @Test
    void silencesTheButtonFromItsFirstMovement() {
        double[] clip = plus(speech(3, -30), whiteNoise(3, -60, 2));
        int moveFrom = clip.length - samples(0.045);
        int clickFrom = clip.length - samples(0.03);
        double[] moving = whiteNoise(0.015, -30, 3);
        for (int i = 0; i < moving.length; i++) clip[moveFrom + i] += moving[i];
        for (int i = clickFrom; i < clip.length; i++) clip[i] = (i % 7 < 3 ? 1 : -1);
        double[] before = clip.clone();

        int end = ReleaseClick.fadeOut(clip, 0, clip.length, RATE);

        int ms = RATE / 1000;
        assertTrue(end <= moveFrom, "silence starts " + (end - moveFrom) / ms + " ms after the movement");
        assertTrue(end >= moveFrom - (ReleaseClick.MARGIN_MS + 1) * ms,
                "silence starts " + (moveFrom - end) / ms + " ms before the movement");
        for (int i = end; i < clip.length; i++) assertEquals(0, clip[i]);
        int fadeFrom = end - ReleaseClick.FADE_MS * ms;
        for (int i = 0; i < fadeFrom; i++) assertEquals(before[i], clip[i]);
    }

    @Test
    void neverCutsMoreThanTheLeadInLimitBeforeTheClick() {
        // A voice at -30 dBFS, then 60 ms of loud handling noise running into the click.
        double[] clip = sine(3, 300, -30);
        int clickFrom = clip.length - samples(0.03);
        double[] handling = whiteNoise(0.06, -15, 4);
        for (int i = 0; i < handling.length; i++) clip[clickFrom - handling.length + i] += handling[i];
        for (int i = clickFrom; i < clip.length; i++) clip[i] = (i % 7 < 3 ? 1 : -1);

        int end = ReleaseClick.fadeOut(clip, 0, clip.length, RATE);

        int ms = RATE / 1000;
        int limit = clickFrom - (ReleaseClick.MAX_LEAD_IN_MS + ReleaseClick.MARGIN_MS) * ms;
        assertEquals(limit, end, ms, "silence starts " + (clickFrom - end) / ms + " ms before the click");
    }
}
