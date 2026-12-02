package com.smartdoorbell.gateway.service.voice;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.sine;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.toneDb;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The FFT, the high-pass filter and WAV reading and writing. */
class VoiceBuildingBlocksTest {

    @Test
    void fftFindsASineAndInvertsExactly() {
        int size = 64;
        double[] re = new double[size];
        double[] im = new double[size];
        for (int i = 0; i < size; i++) re[i] = Math.cos(2 * Math.PI * 5 * i / size);
        double[] original = re.clone();
        Fft fft = new Fft(size);

        fft.transform(re, im, false);
        assertEquals(size / 2.0, re[5], 1e-9);
        assertEquals(size / 2.0, re[size - 5], 1e-9);
        assertEquals(0, Math.hypot(re[6], im[6]), 1e-9);

        fft.transform(re, im, true);
        assertArrayEquals(original, re, 1e-12);
    }

    @Test
    void noiseFloorDeepensOnlyUnderASteadyToneAboveOneKilohertz() {
        int bins = NoiseReducer.FRAME / 2 + 1;
        double[] noise = new double[bins];
        java.util.Arrays.fill(noise, 1e-8);
        noise[93] = 16e-8;   // 2906 Hz, 12 dB over its neighbours
        noise[94] = 4e-8;    // the same tone, spread into the next bin
        noise[16] = 16e-8;   // 500 Hz
        noise[150] = 3e-8;   // 4688 Hz, under 6 dB: ordinary unevenness
        double floor = 0.25;

        double[] floors = NoiseReducer.floors(noise, floor, 16000);

        assertEquals(floor / 4, floors[93], 1e-12);
        assertEquals(floor, floors[16], 0);
        assertEquals(floor, floors[150], 0);
        assertEquals(floor / 2, floors[94], 1e-12);
        assertEquals(floor, floors[92], 0);
        assertEquals(floor, floors[200], 0);
    }

    @Test
    void highPassResponseMatchesItsDescription() {
        assertEquals(0, attenuation(1000), 0.1);
        assertEquals(-3, attenuation(100), 0.3);
        assertEquals(-17.6, attenuation(50), 0.5);
        assertEquals(-34.2, attenuation(30), 1.0);
    }

    private static double attenuation(double hz) {
        double[] tone = sine(2, hz, -20);
        double[] filtered = HighPass.apply(tone, SyntheticVoices.RATE);
        int from = SyntheticVoices.RATE / 2;
        int to = tone.length - SyntheticVoices.RATE / 2;
        return toneDb(filtered, hz, from, to) - toneDb(tone, hz, from, to);
    }

    @Test
    void wavRoundTripKeepsEverySample() {
        short[] samples = {0, 1, -1, 32767, -32768, 1234, -4321};

        byte[] wav = Wav.write(samples);

        assertEquals(44 + samples.length * 2, wav.length);
        assertArrayEquals(samples, Wav.read(wav));
    }

    @Test
    void wavReaderSkipsChunksBeforeTheData() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] canonical = Wav.write(new short[] {5, -5, 7});
        bytes.write(canonical, 0, 36);
        bytes.writeBytes("LIST".getBytes(StandardCharsets.US_ASCII));
        bytes.writeBytes(le32(3));
        bytes.writeBytes(new byte[] {1, 2, 3, 0});
        bytes.write(canonical, 36, canonical.length - 36);

        assertArrayEquals(new short[] {5, -5, 7}, Wav.read(bytes.toByteArray()));
    }

    @Test
    void wavReaderRejectsOtherFormats() {
        byte[] stereo = Wav.write(new short[] {1, 2});
        stereo[22] = 2;
        byte[] eightKilohertz = Wav.write(new short[] {1, 2});
        ByteBuffer.wrap(eightKilohertz).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 8000);

        assertNull(Wav.read(stereo));
        assertNull(Wav.read(eightKilohertz));
        assertNull(Wav.read("not a wav file at all".getBytes(StandardCharsets.US_ASCII)));
        assertNull(Wav.read(null));
    }

    private static byte[] le32(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
