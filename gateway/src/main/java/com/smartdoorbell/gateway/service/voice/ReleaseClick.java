package com.smartdoorbell.gateway.service.voice;

/**
 * Fades out the button's click at the end of a held-button recording.
 *
 * <p>The recording stops about 20 ms after the visitor lets go, so it ends on
 * the click of the button being released: full scale, 30 to 40 dB louder
 * than the speech, starting 20 to 45 ms before the end, and led in by 10 to
 * 25 ms of quieter noise from the button moving. None of it is worth keeping.
 * The last {@value #SEARCH_MS} ms are searched for the click; from there the
 * start of the release is traced back through the frames that stay
 * {@value #LEAD_IN_ABOVE_BEFORE_DB} dB above the quiet before it, at most
 * {@value #MAX_LEAD_IN_MS} ms, so a last word running into the release loses
 * no more than that. The clip fades out over {@value #FADE_MS} ms just before
 * the release and is silent from there on. A clip without such a click is
 * left as it is.
 */
final class ReleaseClick {

    static final int SEARCH_MS = 100;
    static final int FADE_MS = 10;
    /** Margin kept between the end of the fade and the release's first loud millisecond. */
    static final int MARGIN_MS = 2;
    /** The click is at least this much louder than the 200 ms before the search window. */
    static final double ABOVE_BEFORE_DB = 20;
    /** And it reaches at least this peak level, in dBFS. */
    static final double MIN_PEAK_DB = -12;
    /** The button's lead-in noise stays this much louder than the 200 ms before the search window. */
    static final double LEAD_IN_ABOVE_BEFORE_DB = 10;
    static final int MAX_LEAD_IN_MS = 30;
    private static final int BEFORE_MS = 200;

    private ReleaseClick() {}

    /**
     * Fades out a release click in place.
     *
     * @param samples the clip; changed only when a click is found
     * @param first index of the first sample that is not digital silence
     * @param end index after the last sample that is not digital silence
     * @return the new end of the clip: where the fade reaches silence, or
     *         {@code end} when no click was found
     */
    static int fadeOut(double[] samples, int first, int end, int sampleRate) {
        int ms = sampleRate / 1000;
        int searchFrom = Math.max(first, end - SEARCH_MS * ms);
        int beforeFrom = Math.max(first, searchFrom - BEFORE_MS * ms);
        if (searchFrom - beforeFrom < 10 * ms) return end;

        double before = rms(samples, beforeFrom, searchFrom);
        double loud = Math.max(before, 1e-6) * Math.pow(10, ABOVE_BEFORE_DB / 20);
        double minPeak = Math.pow(10, MIN_PEAK_DB / 20);
        int click = -1;
        for (int start = searchFrom; start + ms <= end; start += ms) {
            if (rms(samples, start, start + ms) >= loud && peak(samples, start, start + ms) >= minPeak) {
                click = start;
                break;
            }
        }
        if (click < 0) return end;

        double leadIn = Math.max(before, 1e-6) * Math.pow(10, LEAD_IN_ABOVE_BEFORE_DB / 20);
        int release = click;
        while (release - ms >= searchFrom && click - (release - ms) <= MAX_LEAD_IN_MS * ms
                && rms(samples, release - ms, release) >= leadIn) {
            release -= ms;
        }
        int silentFrom = Math.max(first, release - MARGIN_MS * ms);
        int fadeFrom = Math.max(first, silentFrom - FADE_MS * ms);
        for (int i = fadeFrom; i < silentFrom; i++) {
            double t = (double) (i - fadeFrom) / (silentFrom - fadeFrom);
            samples[i] *= 0.5 + 0.5 * Math.cos(Math.PI * t);
        }
        for (int i = silentFrom; i < end; i++) samples[i] = 0;
        return silentFrom;
    }

    private static double rms(double[] samples, int from, int to) {
        double sum = 0;
        for (int i = from; i < to; i++) sum += samples[i] * samples[i];
        return Math.sqrt(sum / (to - from));
    }

    private static double peak(double[] samples, int from, int to) {
        double peak = 0;
        for (int i = from; i < to; i++) peak = Math.max(peak, Math.abs(samples[i]));
        return peak;
    }
}
