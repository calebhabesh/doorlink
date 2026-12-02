package com.smartdoorbell.gateway.service.voice;

/**
 * Cleans a visitor's voice message (16 kHz mono 16-bit PCM):
 * <ol>
 *   <li>fades out the button's release click at the end ({@link ReleaseClick});</li>
 *   <li>removes DC offset and rumble below about 100 Hz ({@link HighPass});</li>
 *   <li>lowers steady background noise, steady whistles, the hallway's
 *       echo and the hiss above 7 kHz ({@link NoiseReducer});</li>
 *   <li>brings the speech to a consistent loudness and limits peaks
 *       ({@link Leveler}).</li>
 * </ol>
 *
 * <p>The result reports the noise floor and speech level before and after,
 * measured on the same moments of the clip (see {@link VoiceLevels}). The
 * "before" figures are taken from the original with only its DC offset
 * removed.
 */
public final class VoiceCleaner {

    public static final int SAMPLE_RATE = Wav.SAMPLE_RATE;
    /** The deepest cut the noise reduction makes at any frequency. */
    static final double NOISE_FLOOR_DB = -12;
    /**
     * Reverberation time of the doorbell's hallway: about 1 s (0.7 to 1.4 s),
     * measured on 2026-12-02 from how the doorbell's own chime died away at
     * the start of three recordings. The doorbell never moves, so this is a
     * fixed setting rather than estimated per clip.
     */
    static final double HALLWAY_REVERB_SECONDS = 1.0;
    /**
     * A held-button recording stops about 20 ms after the button is let go,
     * so it ends on the button's click, which can reach full scale. The click
     * is faded out, and the last 100 ms are also left out of the level
     * measurements so a click that was not found cannot pass for loud speech;
     * the limiter still catches it.
     */
    static final int RELEASE_CLICK_SAMPLES = SAMPLE_RATE / 10;

    /**
     * @param samples the cleaned clip, the same length as the original
     * @param noiseBeforeDb noise floor of the original, in dBFS, or null for a silent clip
     * @param noiseAfterDb noise floor of the cleaned clip, or null
     * @param speechBeforeDb speech level of the original, or null when no speech was found
     * @param speechAfterDb speech level of the cleaned clip, or null
     * @param gainDb the leveling gain applied
     */
    public record Result(short[] samples, Double noiseBeforeDb, Double noiseAfterDb,
                         Double speechBeforeDb, Double speechAfterDb, double gainDb) {}

    private final double reverbSeconds;

    /** A cleaner for the doorbell's hallway. */
    public VoiceCleaner() {
        this(HALLWAY_REVERB_SECONDS);
    }

    /** @param reverbSeconds the room's reverberation time; 0 leaves the echo alone */
    VoiceCleaner(double reverbSeconds) {
        this.reverbSeconds = reverbSeconds;
    }

    public Result clean(short[] pcm) {
        int n = pcm.length;
        int first = 0;
        while (first < n && pcm[first] == 0) first++;
        int end = n;
        while (end > first && pcm[end - 1] == 0) end--;
        if (first == end) return new Result(pcm.clone(), null, null, null, null, 0);

        double[] original = new double[n];
        double mean = 0;
        for (int i = first; i < end; i++) mean += pcm[i];
        mean /= (end - first) * 32768.0;
        for (int i = 0; i < n; i++) original[i] = pcm[i] / 32768.0 - mean;

        double[] working = original.clone();
        int audibleEnd = ReleaseClick.fadeOut(working, first, end, SAMPLE_RATE);
        double[] filtered = HighPass.apply(working, SAMPLE_RATE);
        int measuredEnd = Math.max(first, end - RELEASE_CLICK_SAMPLES);
        VoiceLevels.Blocks blocks = VoiceLevels.choose(filtered, first, measuredEnd);
        double[] reduced = NoiseReducer.reduce(filtered, first, audibleEnd, NOISE_FLOOR_DB,
                reverbSeconds, SAMPLE_RATE);
        double gainDb = Leveler.gainDb(VoiceLevels.measure(reduced, blocks.speech()));
        double[] leveled = Leveler.apply(reduced, gainDb, SAMPLE_RATE);

        short[] samples = new short[n];
        for (int i = 0; i < n; i++) {
            long value = Math.round(leveled[i] * 32768);
            samples[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
        }
        double[] cleaned = new double[n];
        for (int i = 0; i < n; i++) cleaned[i] = samples[i] / 32768.0;
        return new Result(samples,
                VoiceLevels.measure(original, blocks.quiet()),
                VoiceLevels.measure(cleaned, blocks.quiet()),
                VoiceLevels.measure(original, blocks.speech()),
                VoiceLevels.measure(cleaned, blocks.speech()),
                gainDb);
    }

    /** Convenience for WAV bytes; null when they are not the doorbell's format. */
    public Result cleanWav(byte[] wav) {
        short[] samples = Wav.read(wav);
        return samples == null ? null : clean(samples);
    }

    public static byte[] toWav(short[] samples) {
        return Wav.write(samples);
    }
}
