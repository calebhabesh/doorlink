package com.smartdoorbell.gateway.service.voice;

/**
 * Brings speech to a consistent loudness with one gain for the whole clip,
 * then a peak limiter so nothing clips.
 *
 * <p>The boost is capped at 21 dB: past that the remaining noise and the
 * microphone's own hiss come up with the voice. Visitors in the hallway
 * record at about -37 dBFS, and the echo reduction takes about 3 dB more off
 * the measured speech, so a lower cap left most messages short of the target.
 * A clip with no speech blocks (see {@link VoiceLevels}) keeps its level.
 *
 * <p>The limiter looks 3 ms ahead, so the gain is already down when a peak
 * (the button's click, a knock) arrives, and recovers over about 60 ms. Its
 * gain at any sample is an average of values that are each no higher than
 * that sample needs, so no sample can exceed the ceiling.
 */
final class Leveler {

    static final double TARGET_DB = -20;
    static final double MAX_BOOST_DB = 21;
    static final double MAX_CUT_DB = -12;
    static final double CEILING = Math.pow(10, -1 / 20.0);
    static final int LOOKAHEAD = 48;
    static final double RELEASE_MS = 60;

    private Leveler() {}

    /** The gain that brings the speech level to the target, within the caps. */
    static double gainDb(Double speechDb) {
        if (speechDb == null) return 0;
        return Math.max(MAX_CUT_DB, Math.min(MAX_BOOST_DB, TARGET_DB - speechDb));
    }

    static double[] apply(double[] samples, double gainDb, int sampleRate) {
        double gain = Math.pow(10, gainDb / 20);
        double[] out = new double[samples.length];
        boolean overs = false;
        for (int i = 0; i < samples.length; i++) {
            out[i] = samples[i] * gain;
            if (Math.abs(out[i]) > CEILING) overs = true;
        }
        if (overs) limit(out, sampleRate);
        return out;
    }

    private static void limit(double[] x, int sampleRate) {
        int n = x.length;
        double[] needed = new double[n];
        for (int i = 0; i < n; i++) {
            double peak = Math.abs(x[i]);
            needed[i] = peak > CEILING ? CEILING / peak : 1;
        }
        // Lowest gain any sample within the look-ahead on either side needs.
        double[] held = new double[n];
        for (int i = 0; i < n; i++) {
            double lowest = 1;
            for (int j = Math.max(0, i - LOOKAHEAD); j <= Math.min(n - 1, i + LOOKAHEAD); j++) {
                lowest = Math.min(lowest, needed[j]);
            }
            held[i] = lowest;
        }
        double release = 1 - Math.exp(-1000.0 / (RELEASE_MS * sampleRate));
        double level = 1;
        for (int i = 0; i < n; i++) {
            level = Math.min(held[i], level + (1 - level) * release);
            held[i] = level;
        }
        // A moving average over the same window turns the steps into ramps.
        double sum = 0;
        int from = 0;
        int to = -1;
        for (int i = 0; i < n; i++) {
            while (to < Math.min(n - 1, i + LOOKAHEAD)) sum += held[++to];
            while (from < i - LOOKAHEAD) sum -= held[from++];
            x[i] *= sum / (to - from + 1);
        }
    }
}
