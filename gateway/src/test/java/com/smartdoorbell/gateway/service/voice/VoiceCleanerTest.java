package com.smartdoorbell.gateway.service.voice;

import org.junit.jupiter.api.Test;

import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.pcm;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.plus;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.samples;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.sine;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.speech;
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

    private final VoiceCleaner cleaner = new VoiceCleaner();

    @Test
    void lowersTheNoiseFloorWellBelowTheSpeech() {
        short[] clip = pcm(plus(speech(4, -30), whiteNoise(4, -55, 1)));

        VoiceCleaner.Result result = cleaner.clean(clip);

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
        VoiceCleaner.Result result = cleaner.clean(
                pcm(plus(speech(4, -32), whiteNoise(4, -65, 2))));

        assertEquals(Leveler.TARGET_DB, result.speechAfterDb(), 1.0);
        assertEquals(Leveler.TARGET_DB - result.speechBeforeDb(), result.gainDb(), 1.0);
    }

    @Test
    void turnsDownLoudSpeechToTheTarget() {
        VoiceCleaner.Result result = cleaner.clean(
                pcm(plus(speech(4, -12), whiteNoise(4, -60, 3))));

        assertEquals(Leveler.TARGET_DB, result.speechAfterDb(), 1.0);
        assertTrue(result.gainDb() < 0);
    }

    @Test
    void capsTheBoost() {
        VoiceCleaner.Result result = cleaner.clean(
                pcm(plus(speech(4, -50), whiteNoise(4, -80, 4))));

        assertEquals(Leveler.MAX_BOOST_DB, result.gainDb(), 1e-9);
        assertEquals(result.speechBeforeDb() + Leveler.MAX_BOOST_DB, result.speechAfterDb(), 1.0);
    }

    @Test
    void limitsTheReleaseClickWithoutLettingItSetTheLevel() {
        double[] voice = plus(speech(4, -32), whiteNoise(4, -65, 5));
        double[] clip = voice.clone();
        // The button's click in the last 40 ms, at full scale.
        for (int i = clip.length - samples(0.04); i < clip.length; i++) {
            clip[i] += (i % 7 < 3 ? 1 : -1);
        }

        VoiceCleaner.Result result = cleaner.clean(pcm(clip));

        int peak = 0;
        for (short sample : result.samples()) peak = Math.max(peak, Math.abs(sample));
        assertTrue(peak <= Math.ceil(Leveler.CEILING * 32768), "peak " + peak);
        assertEquals(cleaner.clean(pcm(voice)).gainDb(), result.gainDb(), 0.1);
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

        VoiceCleaner.Result result = cleaner.clean(pcm(clip));
        double[] cleaned = toDouble(result.samples());

        int to = (int) (clip.length * 0.7);
        for (double hz : new double[] {1000, 3000}) {
            double change = toneDb(cleaned, hz, 0, to) - toneDb(clip, hz, 0, to);
            assertEquals(result.gainDb(), change, 1.0, hz + " Hz");
        }
        double hissChange = toneDb(cleaned, 7700, 0, to) - toneDb(clip, 7700, 0, to);
        assertEquals(NoiseReducer.HISS_SHELF_DB, hissChange - result.gainDb(), 1.5);
    }

    @Test
    void learnsTheNoiseAfterTheMicrophoneStartsNotFromItsSilentLeadIn() {
        double[] voice = plus(speech(4, -30), whiteNoise(4, -55, 7));
        double[] clip = new double[voice.length + samples(0.3)];
        System.arraycopy(voice, 0, clip, samples(0.3), voice.length);

        VoiceCleaner.Result result = cleaner.clean(pcm(clip));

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
