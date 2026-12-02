package com.smartdoorbell.gateway.service.photo;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PlaneOpsTest {

    @Test
    void median3x3MatchesSortingEachNeighbourhood() {
        int width = 37;
        int height = 23;
        float[] plane = randomLevels(width, height, 1);

        float[] fast = PlaneOps.median3x3(plane, width, height);

        float[] expected = new float[plane.length];
        float[] window = new float[9];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int k = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        window[k++] = plane[PlaneOps.reflect(y + dy, height) * width
                                + PlaneOps.reflect(x + dx, width)];
                    }
                }
                Arrays.sort(window);
                expected[y * width + x] = window[4];
            }
        }
        assertArrayEquals(expected, fast);
    }

    @Test
    void horizontalMedianMatchesSortingEachWindow() {
        for (int[] shape : new int[][] {{50, 7, 2}, {50, 7, 12}, {5, 3, 12}}) {
            int width = shape[0];
            int height = shape[1];
            int radius = shape[2];
            float[] plane = randomLevels(width, height, radius);

            float[] fast = PlaneOps.horizontalMedian(plane, width, height, radius);

            float[] expected = new float[plane.length];
            float[] window = new float[2 * radius + 1];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    for (int k = -radius; k <= radius; k++) {
                        window[k + radius] = plane[y * width + PlaneOps.reflect(x + k, width)];
                    }
                    Arrays.sort(window);
                    expected[y * width + x] = window[radius];
                }
            }
            assertArrayEquals(expected, fast, "width " + width + ", radius " + radius);
        }
    }

    @Test
    void reflectsIndicesLikeTheUsualBorderModes() {
        assertEquals(1, PlaneOps.reflect(-2, 5));
        assertEquals(0, PlaneOps.reflect(-1, 5));
        assertEquals(4, PlaneOps.reflect(5, 5));
        assertEquals(1, PlaneOps.reflect101(-1, 5));
        assertEquals(3, PlaneOps.reflect101(5, 5));
        assertEquals(0, PlaneOps.reflect101(7, 1));
    }

    @Test
    void measuresTheNoiseLevelForEachBrightness() {
        int size = 300 * 300;
        float[] guide = new float[size];
        float[] detail = new float[size];
        Random random = new Random(2);
        for (int i = 0; i < size; i++) {
            boolean dark = i < size / 2;
            guide[i] = dark ? 30 : 180;
            detail[i] = Math.round(random.nextGaussian() * (dark ? 12 : 6));
        }

        float[] noise = PlaneOps.noiseByBrightness(guide, detail);

        assertEquals(12, noise[24], 0.6);
        assertEquals(6, noise[184], 0.4);
        assertEquals(noise[24], noise[0], 1e-6, "flat below the first band");
        assertEquals(noise[184], noise[255], 1e-6, "flat above the last band");
        assertEquals((noise[24] + noise[184]) / 2, noise[104], 0.01, "interpolated between");
    }

    @Test
    void gaussianBlurKeepsAFlatPlaneFlat() {
        float[] plane = new float[40 * 30];
        Arrays.fill(plane, 77f);

        float[] blurred = PlaneOps.gaussianBlur(plane, 40, 30, 4, 16);

        for (float value : blurred) assertEquals(77f, value, 1e-3);
    }

    private static float[] randomLevels(int width, int height, long seed) {
        Random random = new Random(seed);
        float[] plane = new float[width * height];
        for (int i = 0; i < plane.length; i++) plane[i] = random.nextInt(256);
        return plane;
    }
}
