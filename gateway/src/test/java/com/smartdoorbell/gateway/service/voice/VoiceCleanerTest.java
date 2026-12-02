package com.smartdoorbell.gateway.service.voice;

import org.junit.jupiter.api.Test;

import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.pcm;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.plus;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.reverberate;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.samples;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.sine;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.speech;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.tailToSyllableDb;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.toDouble;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.toneDb;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.tones;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.whiteNoise;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceCleanerTest {

    /** What the gateway runs: tuned for the doorbell's echoey hallway. */
    private final VoiceCleaner cleaner = new VoiceCleaner();
    /**
     * Echo reduction off. The echo reduction also trims a few dB from
     * sustained dry sounds (see the echo tests below), so the exact noise and
     * level checks run without it.
     */
    private final VoiceCleaner dry = new VoiceCleaner(0);

    @Test
    void lowersTheNoiseFloorWellBelowTheSpeech() {
        short[] clip = pcm(plus(speech(4, -30), whiteNoise(4, -55, 1)));

        VoiceCleaner.Result result = dry.clean(clip);

        assertEquals(clip.length, result.samples().length);
        double snrBefore = result.speechBeforeDb() - result.noiseBeforeDb();
        double snrAfter = result.speechAfterDb() - result.noiseAfterDb();
        assertTrue(snrAfter - snrBefore >= 9,
                "speech-to-noise gained only " + (snrAfter - snrBefore) + " dB");
        // The floor caps the cut, so the noise is lowered, not gated to silence.
        assertTrue(snrAfter - snrBefore <= 15,
                "speech-to-noise gained " + (snrAfter - snrBefore) + " dB, past the floor");
    }

    @Test
    void levelsQuietSpeechToTheTarget() {
        VoiceCleaner.Result result = dry.clean(
                pcm(plus(speech(4, -32), whiteNoise(4, -65, 2))));

        assertEquals(Leveler.TARGET_DB, result.speechAfterDb(), 1.0);
        assertEquals(Leveler.TARGET_DB - result.speechBeforeDb(), result.gainDb(), 1.0);
    }

    @Test
    void turnsDownLoudSpeechToTheTarget() {
        VoiceCleaner.Result result = dry.clean(
                pcm(plus(speech(4, -12), whiteNoise(4, -60, 3))));

        assertEquals(Leveler.TARGET_DB, result.speechAfterDb(), 1.0);
        assertTrue(result.gainDb() < 0);
    }

    @Test
    void capsTheBoost() {
        VoiceCleaner.Result result = dry.clean(
                pcm(plus(speech(4, -50), whiteNoise(4, -80, 4))));

        assertEquals(Leveler.MAX_BOOST_DB, result.gainDb(), 1e-9);
        assertEquals(result.speechBeforeDb() + Leveler.MAX_BOOST_DB, result.speechAfterDb(), 1.0);
    }

    @Test
    void fadesOutTheReleaseClickWithoutLettingItSetTheLevel() {
        double[] voice = plus(speech(4, -32), whiteNoise(4, -65, 5));
        double[] clip = voice.clone();
        // The button moving (15 ms of noise), then its click in the last 30 ms at full scale.
        double[] moving = whiteNoise(0.015, -25, 10);
        int clickFrom = clip.length - samples(0.03);
        for (int i = 0; i < moving.length; i++) clip[clickFrom - moving.length + i] += moving[i];
        for (int i = clickFrom; i < clip.length; i++) clip[i] += (i % 7 < 3 ? 1 : -1);

        VoiceCleaner.Result result = cleaner.clean(pcm(clip));

        short[] samples = result.samples();
        int peak = 0;
        for (int i = clickFrom - moving.length; i < samples.length; i++) {
            peak = Math.max(peak, Math.abs(samples[i]));
        }
        assertTrue(peak < 0.01 * 32768, "the release still peaks at " + peak);
        assertEquals(0, samples[samples.length - 1]);
        assertEquals(cleaner.clean(pcm(voice)).gainDb(), result.gainDb(), 0.1);
    }

    @Test
    void shortensTheEchoOfAnEchoeyRoom() {
        double[] clip = plus(reverberate(speech(5, -32), 1.0), whiteNoise(5, -70, 11));

        double withEcho = tailToSyllableDb(toDouble(dry.clean(pcm(clip)).samples()));
        double reduced = tailToSyllableDb(toDouble(cleaner.clean(pcm(clip)).samples()));

        // Measured 2.1 dB here; 2.6 to 3.9 dB on the hallway recordings of 2026-12-02.
        assertTrue(reduced <= withEcho - 1.5,
                "echo tails went from " + withEcho + " to only " + reduced + " dB");
    }

    @Test
    void echoReductionCostsADryVoiceOnlyAFewDecibels() {
        short[] clip = pcm(plus(speech(4, -32), whiteNoise(4, -65, 2)));

        double extraGain = cleaner.clean(clip).gainDb() - dry.clean(clip).gainDb();

        // Sustained vowels lose a little level, which the leveler makes up.
        assertTrue(extraGain >= 0 && extraGain <= 4, "extra gain " + extraGain + " dB");
    }

    @Test
    void stillLowersTheNoiseWellBelowTheSpeechWithEchoReduction() {
        VoiceCleaner.Result result = cleaner.clean(pcm(plus(speech(4, -30), whiteNoise(4, -55, 1))));

        double snrGain = (result.speechAfterDb() - result.noiseAfterDb())
                - (result.speechBeforeDb() - result.noiseBeforeDb());
        assertTrue(snrGain >= 7, "speech-to-noise gained only " + snrGain + " dB");
    }

    @Test
    void removesDcOffsetAndRumble() {
        double[] voice = speech(4, -30);
        double[] clip = plus(voice, sine(4, 30, -30));
        for (int i = 0; i < clip.length; i++) clip[i] += 0.05;

        VoiceCleaner.Result result = cleaner.clean(pcm(clip));
        double[] cleaned = toDouble(result.samples());

        double mean = 0;
        for (double sample : cleaned) mean += sample;
        mean /= cleaned.length;
        assertEquals(0, mean, 1e-3);
        double rumbleChange = toneDb(cleaned, 30, 0, cleaned.length)
                - toneDb(clip, 30, 0, clip.length);
        assertTrue(rumbleChange - result.gainDb() <= -30,
                "rumble fell only " + (rumbleChange - result.gainDb()) + " dB");
    }

    @Test
    void keepsTheVoiceBandAndTrimsTheHissBand() {
        double[] clip = plus(tones(4, -30, 1000, 3000, 7700), whiteNoise(4, -70, 6));

        VoiceCleaner.Result result = dry.clean(pcm(clip));
        double[] cleaned = toDouble(result.samples());

        int to = (int) (clip.length * 0.7);
        for (double hz : new double[] {1000, 3000}) {
            double change = toneDb(cleaned, hz, 0, to) - toneDb(clip, hz, 0, to);
            assertEquals(result.gainDb(), change, 1.0, hz + " Hz");
        }
        double hissChange = toneDb(cleaned, 7700, 0, to) - toneDb(clip, 7700, 0, to);
        assertEquals(NoiseReducer.HISS_SHELF_DB, hissChange - result.gainDb(), 1.5);
    }

    /**
     * A steady whistle like the hallway's 2906 Hz one. What is left of it is
     * about as loud as the hiss in the same bins, so a whistle 10 dB over the
     * hiss falls about 8 dB further than the hiss does (its spread into the
     * neighbouring bins is weaker, so they are cut less).
     */
    @Test
    void turnsASteadyWhistleDownToTheHissAroundIt() {
        double change = quietToneChange(2906.25);

        assertTrue(change <= VoiceCleaner.NOISE_FLOOR_DB - 6,
                "the whistle fell only " + -change + " dB, against the hiss's "
                        + -VoiceCleaner.NOISE_FLOOR_DB);
    }

    /** Peaks this low in the quietest frames are usually the voice ringing in the room. */
    @Test
    void leavesSteadyPeaksBelowOneKilohertzAtTheUsualFloor() {
        assertEquals(VoiceCleaner.NOISE_FLOOR_DB, quietToneChange(500), 1.5);
    }

    /**
     * How much a steady tone about 10 dB over the hiss in its bin falls, apart
     * from the level gain, in the speechless last 30% of a clip.
     */
    private double quietToneChange(double hz) {
        // Against white noise at -60 dBFS, a -72 dBFS tone stands 10 dB over
        // the noise in its 31 Hz bin.
        double[] clip = plus(speech(4, -30), whiteNoise(4, -60, 9), sine(4, hz, -72));
        VoiceCleaner.Result result = dry.clean(pcm(clip));
        double[] cleaned = toDouble(result.samples());
        int from = (int) (clip.length * 0.75);
        return toneDb(cleaned, hz, from, clip.length) - toneDb(clip, hz, from, clip.length)
                - result.gainDb();
    }

    @Test
    void learnsTheNoiseAfterTheMicrophoneStartsNotFromItsSilentLeadIn() {
        double[] voice = plus(speech(4, -30), whiteNoise(4, -55, 7));
        double[] clip = new double[voice.length + samples(0.3)];
        System.arraycopy(voice, 0, clip, samples(0.3), voice.length);

        VoiceCleaner.Result result = dry.clean(pcm(clip));

        assertEquals(clip.length, result.samples().length);
        double snrGain = (result.speechAfterDb() - result.noiseAfterDb())
                - (result.speechBeforeDb() - result.noiseBeforeDb());
        assertTrue(snrGain >= 9, "speech-to-noise gained only " + snrGain + " dB");
    }

    @Test
    void doesNotBoostAClipWithoutSpeech() {
        VoiceCleaner.Result result = cleaner.clean(pcm(whiteNoise(3, -50, 8)));

        assertEquals(0, result.gainDb());
        assertNull(result.speechBeforeDb());
        assertNull(result.speechAfterDb());
        assertNotNull(result.noiseBeforeDb());
        assertEquals(-12, result.noiseAfterDb() - result.noiseBeforeDb(), 1.5);
    }

    @Test
    void leavesADigitallySilentClipSilent() {
        short[] silent = new short[SyntheticVoices.RATE];

        VoiceCleaner.Result result = cleaner.clean(silent);

        assertArrayEquals(silent, result.samples());
        assertNull(result.noiseBeforeDb());
        assertNull(result.speechBeforeDb());
        assertEquals(0, result.gainDb());
    }

    @Test
    void readsAndWritesTheDoorbellsWavFormat() {
        short[] clip = pcm(plus(speech(1.5, -30), whiteNoise(1.5, -60, 9)));

        VoiceCleaner.Result result = cleaner.cleanWav(Wav.write(clip));

        assertNotNull(result);
        assertEquals(clip.length, result.samples().length);
        assertNull(cleaner.cleanWav(new byte[] {1, 2, 3}));
    }
}
