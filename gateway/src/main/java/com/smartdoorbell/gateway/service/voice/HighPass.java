package com.smartdoorbell.gateway.service.voice;

/**
 * Removes DC offset and rumble (handling bumps, traffic, ventilation) below
 * about 100 Hz. A second-order Butterworth high-pass at 80 Hz runs forwards
 * and then backwards, so speech is not shifted in time and the combined
 * response is -3 dB at about 100 Hz, -18 dB at 50 Hz and -34 dB at 30 Hz.
 * Low male voices start at about 85 Hz, so the corner stays below most of
 * their fundamentals.
 */
final class HighPass {

    static final double CUTOFF_HZ = 80;
    /** Mirrored samples added at each end so the filter starts settled. */
    private static final int PAD = 160;

    private HighPass() {}

    static double[] apply(double[] samples, int sampleRate) {
        int n = samples.length;
        if (n < 2) return new double[n];
        double mean = 0;
        for (double sample : samples) mean += sample;
        mean /= n;

        int pad = Math.min(PAD, n - 1);
        double[] work = new double[n + 2 * pad];
        for (int i = 0; i < n; i++) work[pad + i] = samples[i] - mean;
        int last = pad + n - 1;
        for (int i = 1; i <= pad; i++) {
            work[pad - i] = 2 * work[pad] - work[pad + i];
            work[last + i] = 2 * work[last] - work[last - i];
        }

        double w0 = 2 * Math.PI * CUTOFF_HZ / sampleRate;
        double alpha = Math.sin(w0) / (2 * Math.sqrt(0.5));
        double cosW0 = Math.cos(w0);
        double a0 = 1 + alpha;
        double b0 = (1 + cosW0) / 2 / a0;
        double b1 = -(1 + cosW0) / a0;
        double a1 = -2 * cosW0 / a0;
        double a2 = (1 - alpha) / a0;

        filter(work, b0, b1, b0, a1, a2, false);
        filter(work, b0, b1, b0, a1, a2, true);
        double[] out = new double[n];
        System.arraycopy(work, pad, out, 0, n);
        return out;
    }

    private static void filter(double[] x, double b0, double b1, double b2,
                               double a1, double a2, boolean backwards) {
        double z1 = 0;
        double z2 = 0;
        for (int step = 0; step < x.length; step++) {
            int i = backwards ? x.length - 1 - step : step;
            double in = x[i];
            double out = b0 * in + z1;
            z1 = b1 * in - a1 * out + z2;
            z2 = b2 * in - a2 * out;
            x[i] = out;
        }
    }
}
