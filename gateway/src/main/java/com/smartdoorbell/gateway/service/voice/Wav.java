package com.smartdoorbell.gateway.service.voice;

/** Reads and writes the doorbell's recording format: 16 kHz mono 16-bit PCM WAV. */
final class Wav {

    static final int SAMPLE_RATE = 16000;
    private static final int HEADER_BYTES = 44;

    private Wav() {}

    /** The samples, or null when the bytes are not a 16 kHz mono 16-bit PCM WAV. */
    static short[] read(byte[] wav) {
        if (wav == null || wav.length < 12 || !ascii(wav, 0, "RIFF") || !ascii(wav, 8, "WAVE")) {
            return null;
        }
        boolean formatChecked = false;
        int offset = 12;
        while (offset + 8 <= wav.length) {
            long length = le32(wav, offset + 4);
            int body = offset + 8;
            if (ascii(wav, offset, "fmt ")) {
                if (length < 16 || body + 16 > wav.length) return null;
                if (le16(wav, body) != 1 || le16(wav, body + 2) != 1
                        || le32(wav, body + 4) != SAMPLE_RATE || le16(wav, body + 14) != 16) {
                    return null;
                }
                formatChecked = true;
            } else if (ascii(wav, offset, "data")) {
                if (!formatChecked) return null;
                int count = (int) (Math.min(length, wav.length - body) / 2);
                short[] samples = new short[count];
                for (int i = 0, p = body; i < count; i++, p += 2) {
                    samples[i] = (short) ((wav[p] & 0xff) | (wav[p + 1] << 8));
                }
                return samples;
            }
            long next = body + length + (length & 1);
            if (next > wav.length) return null;
            offset = (int) next;
        }
        return null;
    }

    /** A canonical 44-byte-header WAV holding the samples. */
    static byte[] write(short[] samples) {
        int dataBytes = samples.length * 2;
        byte[] wav = new byte[HEADER_BYTES + dataBytes];
        putAscii(wav, 0, "RIFF");
        putLe32(wav, 4, 36 + dataBytes);
        putAscii(wav, 8, "WAVE");
        putAscii(wav, 12, "fmt ");
        putLe32(wav, 16, 16);
        putLe16(wav, 20, 1);
        putLe16(wav, 22, 1);
        putLe32(wav, 24, SAMPLE_RATE);
        putLe32(wav, 28, SAMPLE_RATE * 2);
        putLe16(wav, 32, 2);
        putLe16(wav, 34, 16);
        putAscii(wav, 36, "data");
        putLe32(wav, 40, dataBytes);
        for (int i = 0, p = HEADER_BYTES; i < samples.length; i++, p += 2) {
            wav[p] = (byte) samples[i];
            wav[p + 1] = (byte) (samples[i] >> 8);
        }
        return wav;
    }

    private static boolean ascii(byte[] bytes, int offset, String value) {
        if (offset + value.length() > bytes.length) return false;
        for (int i = 0; i < value.length(); i++) {
            if ((bytes[offset + i] & 0xff) != value.charAt(i)) return false;
        }
        return true;
    }

    private static int le16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static long le32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xffL) | ((bytes[offset + 1] & 0xffL) << 8)
                | ((bytes[offset + 2] & 0xffL) << 16) | ((bytes[offset + 3] & 0xffL) << 24);
    }

    private static void putAscii(byte[] bytes, int offset, String value) {
        for (int i = 0; i < value.length(); i++) bytes[offset + i] = (byte) value.charAt(i);
    }

    private static void putLe16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >> 8);
    }

    private static void putLe32(byte[] bytes, int offset, int value) {
        putLe16(bytes, offset, value);
        putLe16(bytes, offset + 2, value >> 16);
    }
}
