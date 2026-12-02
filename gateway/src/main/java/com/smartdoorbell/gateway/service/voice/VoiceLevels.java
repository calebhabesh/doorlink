package com.smartdoorbell.gateway.service.voice;

import java.util.Arrays;

/**
 * Noise floor and speech level of a clip, in RMS dBFS (a full-scale square
 * wave is 0 dBFS), measured on 50 ms blocks.
 *
 * <ul>
 *   <li>Noise floor: the average level of the quietest 10% of blocks.</li>
 *   <li>Speech level: the average level of the blocks at least 10 dB above
 *       that noise floor.</li>
 * </ul>
 *
 * The blocks are chosen once, on the high-passed original, and both the
 * original and the cleaned copy are measured on those same blocks, so the
 * before and after figures compare the same moments of the recording.
 */
final class VoiceLevels {

    static final int BLOCK = 800;
    static final double QUIET_FRACTION = 0.10;
    static final double SPEECH_ABOVE_NOISE_DB = 10;
    private static final double SILENCE_DB = -120;

    /** Start indices of the quiet blocks and of the speech blocks. */
    record Blocks(int[] quiet, int[] speech) {
        static final Blocks NONE = new Blocks(new int[0], new int[0]);
    }

    private VoiceLevels() {}

    /** Picks the quiet and speech blocks inside [first, end). */
    static Blocks choose(double[] samples, int first, int end) {
        int count = (end - first) / BLOCK;
        if (count == 0) return Blocks.NONE;
        int[] starts = new int[count];
        double[] levels = new double[count];
        Integer[] order = new Integer[count];
        for (int i = 0; i < count; i++) {
            starts[i] = first + i * BLOCK;
            levels[i] = level(samples, new int[] {starts[i]});
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(levels[a], levels[b]));
        int quietCount = Math.max(1, (int) Math.ceil(QUIET_FRACTION * count));
        int[] quiet = new int[quietCount];
        for (int i = 0; i < quietCount; i++) quiet[i] = starts[order[i]];
        Arrays.sort(quiet);

        double noise = level(samples, quiet);
        int[] speech = Arrays.stream(starts)
                .filter(start -> level(samples, new int[] {start}) >= noise + SPEECH_ABOVE_NOISE_DB)
                .toArray();
        return new Blocks(quiet, speech);
    }

    /** Average level of the given blocks, or null when there are none. */
    static Double measure(double[] samples, int[] blocks) {
        return blocks.length == 0 ? null : level(samples, blocks);
    }

    private static double level(double[] samples, int[] blocks) {
        double sum = 0;
        for (int start : blocks) {
            for (int i = start; i < start + BLOCK; i++) sum += samples[i] * samples[i];
        }
        double meanSquare = sum / ((double) blocks.length * BLOCK);
        return meanSquare > 0 ? Math.max(10 * Math.log10(meanSquare), SILENCE_DB) : SILENCE_DB;
    }
}
