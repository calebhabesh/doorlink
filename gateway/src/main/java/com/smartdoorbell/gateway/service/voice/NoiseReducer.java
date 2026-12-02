package com.smartdoorbell.gateway.service.voice;

import java.util.Arrays;

/**
 * Spectral noise and echo reduction with a noise profile learned from each
 * clip.
 *
 * <p>The clip is cut into 32 ms frames (75% overlap). The noise spectrum is
 * the average spectrum of the quietest 15% of frames, so it follows whatever
 * hiss and hum that recording has. Each frame then gets a Wiener gain per
 * frequency, with the "decision-directed" signal-to-noise estimate
 * (Ephraim and Malah), which smooths the gain over time and avoids the
 * twittering "musical noise" of plain spectral subtraction.
 *
 * <p>No frequency is turned down by more than the floor (12 dB by default):
 * a deeper cut makes voices sound thin and watery, and the remaining noise
 * masks what the filter gets wrong. Above about 7 kHz, where the recordings
 * are mostly hiss, a further shelf lowers the band by 12 dB; wideband
 * telephone speech also stops at 7 kHz.
 *
 * <p>Frames that reach into digital silence (the zeros before the microphone
 * starts) are not used for the noise profile; they would make the noise look
 * like nothing and switch the reduction off.
 *
 * <p>Echo: in a reverberant space each sound keeps ringing after it stops,
 * and the ringing dies away at a rate set by the room's reverberation time
 * (the time to fall by 60 dB). The late part of that ringing is estimated per
 * frequency from what was heard {@value #REVERB_DELAY_MS} ms earlier, decayed
 * at the room's rate (Lebart, Boucher and Denbigh, 2001), and treated like
 * extra noise in the same gain, so the same floor limits the cut. Sound from
 * the last {@value #REVERB_DELAY_MS} ms, which carries the voice itself and
 * its earliest reflections, is never counted as echo. Only half of the
 * predicted ringing is removed ({@link #REVERB_WEIGHT}), which shortens the
 * tails without hollowing out sustained vowels.
 *
 * <p>Steady tones: a whistle (the hallway recordings carry one at 2906 Hz)
 * is a narrow peak in the noise profile. The floor alone leaves it standing
 * just as far above the hiss around it, so a frequency whose noise is more
 * than {@value #TONE_ABOVE_DB} dB above its neighbours gets a deeper floor,
 * one that leaves no more of it than of the hiss beside it. Below
 * {@value #TONE_FROM_HZ} Hz the quietest frames still carry the voice's own
 * harmonics ringing in the room, so peaks there are left alone.
 */
final class NoiseReducer {

    static final int FRAME = 512;
    static final int HOP = FRAME / 4;
    static final double QUIET_FRACTION = 0.15;
    static final int MIN_QUIET_FRAMES = 8;
    /** Weight of the previous frame's clean estimate in the decision-directed SNR. */
    static final double SMOOTHING = 0.98;
    private static final double MIN_PRIOR_SNR = Math.pow(10, -25 / 10.0);
    static final double HISS_SHELF_START_HZ = 6800;
    static final double HISS_SHELF_FULL_HZ = 7400;
    static final double HISS_SHELF_DB = -12;
    /** Echo older than this is reduced; anything more recent is left alone. */
    static final int REVERB_DELAY_MS = 48;
    /** Fraction of the predicted late echo that counts as noise. */
    static final double REVERB_WEIGHT = 0.5;
    /** Smoothing of the power spectrum the echo is predicted from (per frame). */
    private static final double ECHO_SMOOTHING = 0.6;
    /** A noise-profile peak this far above its neighbours is a steady tone. */
    static final double TONE_ABOVE_DB = 6;
    /** Steady tones are looked for from this frequency up. */
    static final double TONE_FROM_HZ = 1000;
    /** A peak's neighbours lie within this many bins of it... */
    private static final int TONE_NEIGHBOURS = 8;
    /** ...but outside its main lobe: a Hann window spreads a tone over 2 bins either side. */
    private static final int TONE_LOBE = 2;
    /** Energy below this frequency does not decide which frames are quiet. */
    private static final double QUIET_FROM_HZ = 100;

    private NoiseReducer() {}

    /**
     * @param samples the clip, already high-passed
     * @param first index of the first sample that is not digital silence
     * @param end index after the last sample that is not digital silence
     * @param floorDb the deepest cut for any frequency, e.g. -12
     * @param reverbSeconds the room's reverberation time; 0 turns echo reduction off
     */
    static double[] reduce(double[] samples, int first, int end, double floorDb,
                           double reverbSeconds, int sampleRate) {
        int n = samples.length;
        int bins = FRAME / 2 + 1;
        double[] padded = new double[n + 2 * FRAME];
        System.arraycopy(samples, 0, padded, FRAME, n);
        int frames = (padded.length - FRAME) / HOP + 1;
        double[] window = hann();
        Fft fft = new Fft(FRAME);
        double[] re = new double[FRAME];
        double[] im = new double[FRAME];

        double[] noise = noiseProfile(padded, frames, first, end, window, fft, re, im,
                sampleRate);
        if (noise == null) return samples.clone();

        double[] floors = floors(noise, Math.pow(10, floorDb / 20), sampleRate);
        double[] shelf = hissShelf(bins, sampleRate);
        double[] previousClean = new double[bins];
        int delay = Math.max(1, (int) Math.round(REVERB_DELAY_MS / 1000.0 * sampleRate / HOP));
        // Power falls by 60 dB per reverberation time, so over the delay it
        // keeps 10^(-6 * delay / reverbSeconds) of itself.
        double echoGain = reverbSeconds > 0
                ? REVERB_WEIGHT * Math.pow(10, -6.0 * delay * HOP / sampleRate / reverbSeconds)
                : 0;
        double[] smoothed = new double[bins];
        double[][] history = new double[delay + 1][bins];
        double[] out = new double[padded.length];
        double[] norm = new double[padded.length];
        for (int frame = 0; frame < frames; frame++) {
            int start = frame * HOP;
            load(padded, start, window, re, im);
            fft.transform(re, im, false);
            for (int k = 0; k < bins; k++) {
                double power = re[k] * re[k] + im[k] * im[k];
                smoothed[k] = ECHO_SMOOTHING * smoothed[k] + (1 - ECHO_SMOOTHING) * power;
                // history holds the last delay + 1 frames; this slot is the oldest.
                double[] earlier = history[(frame + 1) % (delay + 1)];
                double echo = echoGain * Math.max(earlier[k] - noise[k], 0);
                history[frame % (delay + 1)][k] = smoothed[k];
                double interference = noise[k] + echo;
                double posterior = power / interference;
                double prior = SMOOTHING * previousClean[k] / interference
                        + (1 - SMOOTHING) * Math.max(posterior - 1, 0);
                prior = Math.max(prior, MIN_PRIOR_SNR);
                double gain = Math.max(prior / (1 + prior), floors[k]);
                previousClean[k] = gain * gain * power;
                gain *= shelf[k];
                re[k] *= gain;
                im[k] *= gain;
                if (k > 0 && k < FRAME / 2) {
                    re[FRAME - k] *= gain;
                    im[FRAME - k] *= gain;
                }
            }
            fft.transform(re, im, true);
            for (int i = 0; i < FRAME; i++) {
                out[start + i] += re[i] * window[i];
                norm[start + i] += window[i] * window[i];
            }
        }

        double[] cleaned = new double[n];
        for (int i = 0; i < n; i++) {
            double weight = norm[FRAME + i];
            cleaned[i] = weight > 1e-9 ? out[FRAME + i] / weight : 0;
        }
        return cleaned;
    }

    /**
     * The floor gain per bin: {@code floorGain}, or deeper where the noise
     * profile has a steady tone, so the tone's remainder is no louder than the
     * remainder of the hiss around it.
     */
    static double[] floors(double[] noise, double floorGain, int sampleRate) {
        int bins = noise.length;
        double[] floors = new double[bins];
        Arrays.fill(floors, floorGain);
        double above = Math.pow(10, TONE_ABOVE_DB / 10);
        int fromBin = (int) Math.ceil(TONE_FROM_HZ * FRAME / sampleRate);
        double[] hiss = new double[bins];
        double[] around = new double[2 * (TONE_NEIGHBOURS - TONE_LOBE)];
        for (int k = Math.max(0, fromBin - TONE_LOBE); k < bins; k++) {
            int count = 0;
            for (int d = TONE_LOBE + 1; d <= TONE_NEIGHBOURS; d++) {
                if (k - d >= 0) around[count++] = noise[k - d];
                if (k + d < bins) around[count++] = noise[k + d];
            }
            hiss[k] = median(around, count);
        }
        // The window spreads a tone over its peak's neighbours too, so the
        // deeper floor covers the whole main lobe.
        for (int peak = fromBin; peak < bins; peak++) {
            if (noise[peak] <= above * hiss[peak]) continue;
            for (int k = peak - TONE_LOBE; k <= Math.min(bins - 1, peak + TONE_LOBE); k++) {
                if (noise[k] > hiss[k]) {
                    floors[k] = Math.min(floors[k], floorGain * Math.sqrt(hiss[k] / noise[k]));
                }
            }
        }
        return floors;
    }

    private static double median(double[] values, int count) {
        double[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return count % 2 == 1 ? sorted[count / 2]
                : 0.5 * (sorted[count / 2 - 1] + sorted[count / 2]);
    }

    /** Average power per bin of the quietest frames, or null when there are none. */
    private static double[] noiseProfile(double[] padded, int frames, int first, int end,
                                         double[] window, Fft fft, double[] re, double[] im,
                                         int sampleRate) {
        int bins = FRAME / 2 + 1;
        int fromBin = (int) Math.ceil(QUIET_FROM_HZ * FRAME / sampleRate);
        double[][] spectra = new double[frames][];
        double[] energy = new double[frames];
        Integer[] candidates = new Integer[frames];
        int count = 0;
        for (int frame = 0; frame < frames; frame++) {
            int start = frame * HOP - FRAME;
            if (start < first || start + FRAME > end) continue;
            load(padded, frame * HOP, window, re, im);
            fft.transform(re, im, false);
            double[] power = new double[bins];
            double total = 0;
            for (int k = 0; k < bins; k++) {
                power[k] = re[k] * re[k] + im[k] * im[k];
                if (k >= fromBin) total += power[k];
            }
            spectra[frame] = power;
            energy[frame] = total;
            candidates[count++] = frame;
        }
        if (count == 0) return null;

        Integer[] ordered = Arrays.copyOf(candidates, count);
        Arrays.sort(ordered, (a, b) -> Double.compare(energy[a], energy[b]));
        int quiet = Math.min(count,
                Math.max(MIN_QUIET_FRAMES, (int) Math.round(QUIET_FRACTION * count)));
        double[] noise = new double[bins];
        for (int i = 0; i < quiet; i++) {
            double[] power = spectra[ordered[i]];
            for (int k = 0; k < bins; k++) noise[k] += power[k] / quiet;
        }
        double tiny = 1e-20;
        for (int k = 0; k < bins; k++) noise[k] = Math.max(noise[k], tiny);
        return noise;
    }

    private static void load(double[] padded, int start, double[] window,
                             double[] re, double[] im) {
        for (int i = 0; i < FRAME; i++) {
            re[i] = padded[start + i] * window[i];
            im[i] = 0;
        }
    }

    /** Periodic Hann window, which sums to a constant at a quarter-frame hop. */
    private static double[] hann() {
        double[] window = new double[FRAME];
        for (int i = 0; i < FRAME; i++) {
            window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / FRAME);
        }
        return window;
    }

    /** Gain per bin of the hiss shelf: 1 up to the start, a cosine ramp, then the shelf. */
    static double[] hissShelf(int bins, int sampleRate) {
        double[] shelf = new double[bins];
        for (int k = 0; k < bins; k++) {
            double hz = (double) k * sampleRate / FRAME;
            double db;
            if (hz <= HISS_SHELF_START_HZ) {
                db = 0;
            } else if (hz >= HISS_SHELF_FULL_HZ) {
                db = HISS_SHELF_DB;
            } else {
                double t = (hz - HISS_SHELF_START_HZ) / (HISS_SHELF_FULL_HZ - HISS_SHELF_START_HZ);
                db = HISS_SHELF_DB * (1 - Math.cos(Math.PI * t)) / 2;
            }
            shelf[k] = Math.pow(10, db / 20);
        }
        return shelf;
    }
}
