package com.smartdoorbell.gateway.service.voice;

import java.util.Random;

/** Test clips at 16 kHz, as floating-point samples where 1.0 is full scale. */
final class SyntheticVoices {

    static final int RATE = 16000;
    private static final double ON_SECONDS = 0.22;
    private static final double OFF_SECONDS = 0.10;
    private static final double RAMP_SECONDS = 0.01;

    private SyntheticVoices() {}

    /**
     * Voiced "syllables" (150 Hz with harmonics up to 3.5 kHz, falling 6 dB
     * per octave), 220 ms on and 100 ms off, over the first 70% of the clip
     * and silence after. The syllables' RMS level is {@code speechDb} dBFS.
     */
    static double[] speech(double seconds, double speechDb) {
        return syllables(seconds, speechDb, new double[] {150}, true);
    }

    /** Syllables made of the given equal-amplitude tones, at {@code speechDb} dBFS. */
    static double[] tones(double seconds, double speechDb, double... hz) {
        return syllables(seconds, speechDb, hz, false);
    }

    static double[] whiteNoise(double seconds, double db, long seed) {
        Random random = new Random(seed);
        double sigma = Math.pow(10, db / 20);
        double[] noise = new double[samples(seconds)];
        for (int i = 0; i < noise.length; i++) noise[i] = random.nextGaussian() * sigma;
        return noise;
    }

    static double[] sine(double seconds, double hz, double db) {
        double amplitude = Math.pow(10, db / 20) * Math.sqrt(2);
        double[] wave = new double[samples(seconds)];
        for (int i = 0; i < wave.length; i++) {
            wave[i] = amplitude * Math.sin(2 * Math.PI * hz * i / RATE);
        }
        return wave;
    }

    /**
     * Adds a room's echo: four parallel feedback comb filters (Schroeder)
     * whose ringing falls by 60 dB in {@code reverbSeconds}, mixed in so the
     * echo carries as much energy as the dry sound.
     */
    static double[] reverberate(double[] dry, double reverbSeconds) {
        double[] delaysMs = {29.7, 37.1, 41.1, 43.7};
        double[] wet = new double[dry.length];
        for (double delayMs : delaysMs) {
            int delay = (int) Math.round(delayMs * RATE / 1000);
            double feedback = Math.pow(10, -3 * (delayMs / 1000) / reverbSeconds);
            double[] comb = new double[dry.length];
            for (int i = 0; i < dry.length; i++) {
                comb[i] = (i >= delay ? dry[i - delay] + feedback * comb[i - delay] : 0);
                wet[i] += comb[i];
            }
        }
        double dryEnergy = 0;
        double wetEnergy = 0;
        for (int i = 0; i < dry.length; i++) {
            dryEnergy += dry[i] * dry[i];
            wetEnergy += wet[i] * wet[i];
        }
        double scale = Math.sqrt(dryEnergy / wetEnergy);
        double[] out = new double[dry.length];
        for (int i = 0; i < dry.length; i++) out[i] = dry[i] + scale * wet[i];
        return out;
    }

    /**
     * Level of the echo tails relative to the syllables, in dB: the energy
     * from 30 ms after each syllable ends until the next one starts, against
     * the middle of the syllables. Lower means less echo.
     */
    static double tailToSyllableDb(double[] samples) {
        int period = samples(ON_SECONDS + OFF_SECONDS);
        int on = samples(ON_SECONDS);
        int voicedEnd = (int) (samples.length * 0.7);
        double tail = 0;
        double syllable = 0;
        for (int i = period; i < voicedEnd; i++) {
            int phase = i % period;
            if (phase >= on + samples(0.03)) tail += samples[i] * samples[i];
            else if (phase >= samples(0.05) && phase < on - samples(0.05)) syllable += samples[i] * samples[i];
        }
        double tailSpan = OFF_SECONDS - 0.03;
        double syllableSpan = ON_SECONDS - 0.10;
        return 10 * Math.log10((tail / tailSpan) / (syllable / syllableSpan));
    }

    static double[] plus(double[]... parts) {
        double[] sum = new double[parts[0].length];
        for (double[] part : parts) {
            for (int i = 0; i < sum.length; i++) sum[i] += part[i];
        }
        return sum;
    }

    static short[] pcm(double[] samples) {
        short[] pcm = new short[samples.length];
        for (int i = 0; i < pcm.length; i++) {
            long value = Math.round(samples[i] * 32768);
            pcm[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
        }
        return pcm;
    }

    static double[] toDouble(short[] pcm) {
        double[] samples = new double[pcm.length];
        for (int i = 0; i < pcm.length; i++) samples[i] = pcm[i] / 32768.0;
        return samples;
    }

    /** Level in dBFS of one frequency over the given span, from its DFT coefficient. */
    static double toneDb(double[] samples, double hz, int from, int to) {
        double re = 0;
        double im = 0;
        for (int i = from; i < to; i++) {
            double angle = 2 * Math.PI * hz * i / RATE;
            re += samples[i] * Math.cos(angle);
            im += samples[i] * Math.sin(angle);
        }
        double amplitude = 2 * Math.hypot(re, im) / (to - from);
        return 20 * Math.log10(amplitude / Math.sqrt(2) + 1e-12);
    }

    static int samples(double seconds) {
        return (int) Math.round(seconds * RATE);
    }

    private static double[] syllables(double seconds, double speechDb, double[] hz,
                                      boolean harmonics) {
        double[] out = new double[samples(seconds)];
        int voicedEnd = (int) (out.length * 0.7);
        int period = samples(ON_SECONDS + OFF_SECONDS);
        int on = samples(ON_SECONDS);
        int ramp = samples(RAMP_SECONDS);
        double sumSquares = 0;
        int voiced = 0;
        for (int i = 0; i < voicedEnd; i++) {
            int phase = i % period;
            if (phase >= on) continue;
            double envelope = Math.min(1, Math.min(phase, on - 1 - phase) / (double) ramp);
            double value = 0;
            for (double base : hz) {
                if (harmonics) {
                    for (int k = 1; base * k <= 3500; k++) {
                        value += Math.sin(2 * Math.PI * base * k * i / RATE) / k;
                    }
                } else {
                    value += Math.sin(2 * Math.PI * base * i / RATE);
                }
            }
            out[i] = value * envelope;
            sumSquares += out[i] * out[i];
            voiced++;
        }
        double scale = Math.pow(10, speechDb / 20) / Math.sqrt(sumSquares / voiced);
        for (int i = 0; i < out.length; i++) out[i] *= scale;
        return out;
    }
}
