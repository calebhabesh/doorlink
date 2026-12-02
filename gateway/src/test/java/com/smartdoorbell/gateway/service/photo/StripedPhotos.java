package com.smartdoorbell.gateway.service.photo;

import java.awt.image.BufferedImage;
import java.util.Random;

/** Synthetic photos with the doorbell camera's column stripes, for tests. */
final class StripedPhotos {
    static final int WIDTH = 640;
    static final int HEIGHT = 480;
    static final int DARK = 30;
    static final int BRIGHT = 200;
    static final int BRIGHT_FROM_X = 480;

    private StripedPhotos() {}

    /**
     * Column offsets that stay the same down each column. The camera's stripes
     * are in brightness (nearly the same in every channel), so all channels
     * share them.
     */
    static int[][] stripes(long seed) {
        Random random = new Random(seed);
        int[][] offsets = new int[3][WIDTH];
        for (int x = 0; x < WIDTH; x++) {
            int offset = (int) Math.round(random.nextGaussian() * 3);
            for (int channel = 0; channel < 3; channel++) {
                offsets[channel][x] = offset;
            }
        }
        return offsets;
    }

    /**
     * A dark scene with grain and column stripes, and a bright band on the
     * right with no stripes, as the camera produces.
     */
    static BufferedImage darkWithColumnStripes(long seed) {
        int[][] offsets = stripes(seed);
        Random grain = new Random(seed + 1);
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int[] rgb = new int[3];
                for (int channel = 0; channel < 3; channel++) {
                    rgb[channel] = x >= BRIGHT_FROM_X ? BRIGHT
                            : clamp(DARK + offsets[channel][x]
                                    + (int) Math.round(grain.nextGaussian() * 2));
                }
                image.getRaster().setPixel(x, y, rgb);
            }
        }
        return image;
    }

    /** A flat area of one colour with Gaussian grain of the given strength. */
    static BufferedImage flatWithGrain(int[] rgb, double grainSigma, long seed) {
        Random grain = new Random(seed);
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
        int[] value = new int[3];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                for (int channel = 0; channel < 3; channel++) {
                    value[channel] = clamp(rgb[channel]
                            + (int) Math.round(grain.nextGaussian() * grainSigma));
                }
                image.getRaster().setPixel(x, y, value);
            }
        }
        return image;
    }

    static BufferedImage bright() {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                image.getRaster().setPixel(x, y, new int[] {BRIGHT, BRIGHT, BRIGHT});
            }
        }
        return image;
    }

    static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
