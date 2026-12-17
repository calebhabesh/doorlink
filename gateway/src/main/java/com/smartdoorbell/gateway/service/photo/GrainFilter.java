package com.smartdoorbell.gateway.service.photo;

import java.util.Arrays;

/**
 * Removes the camera's grain once the stripes are gone, in three steps.
 *
 * <ol>
 *   <li>Speckle: a pixel that differs from the median of its 3x3 neighbourhood
 *       by more than 2.5 noise levels is replaced by that median. These are
 *       the bright and coloured dots and one-pixel streaks.</li>
 *   <li>Brightness grain: non-local means. Each pixel becomes a weighted
 *       average of the pixels within 10 of it whose 7x7 surroundings look like
 *       its own, so flat areas are smoothed and edges are kept. The strength
 *       follows the local brightness, because the camera's noise is much
 *       stronger in shadows: it is 2.2 times the measured noise level at that
 *       brightness.</li>
 *   <li>Colour noise: these photos carry little colour detail, so the colour
 *       is cleaned at a quarter of the resolution (median, then an
 *       edge-preserving bilateral filter) and scaled back up smoothly.</li>
 * </ol>
 */
final class GrainFilter {

    static final float SPECKLE_LEVELS = 2.5f;
    static final int DETAIL_RADIUS = 2;
    static final float STRENGTH = 2.2f;
    static final float[] STRENGTH_BRIGHTNESS = {20, 60, 120, 200};
    static final int SEARCH_RADIUS = 10;
    static final int PATCH_RADIUS = 3;
    static final double BRIGHTNESS_SIGMA = 4;
    static final int BRIGHTNESS_RADIUS = 16;
    static final int COLOUR_SCALE = 4;
    static final int BILATERAL_RADIUS = 4;
    static final double BILATERAL_SPACE_SIGMA = 5;
    static final double BILATERAL_COLOUR_SIGMA = 6;

    /** Weights below exp(-MAX_EXPONENT) = 0.001 count as zero. */
    private static final double MAX_EXPONENT = Math.log(1000);
    private static final int WEIGHT_STEPS = 1024;
    private static final float[] WEIGHTS = new float[WEIGHT_STEPS];
    private static final int STRIP_ROWS = 24;
    private static final double CUBIC_A = -0.75;

    static {
        for (int i = 0; i < WEIGHT_STEPS; i++) {
            WEIGHTS[i] = (float) Math.exp(-MAX_EXPONENT * i / WEIGHT_STEPS);
        }
    }

    private GrainFilter() {}

    /**
     * @param luma speckle-free brightness
     * @param noise noise level for each brightness 0..255
     */
    record Despeckled(float[] luma, float[] noise) {}

    /** Replaces speckles; luma must hold whole numbers 0..255. */
    static Despeckled despeckle(float[] luma, int width, int height) {
        float[] median = PlaneOps.median3x3(luma, width, height);
        float[] detail = PlaneOps.horizontalMedian(luma, width, height, DETAIL_RADIUS);
        for (int i = 0; i < detail.length; i++) {
            detail[i] = luma[i] - detail[i];
        }
        float[] noise = PlaneOps.noiseByBrightness(median, detail);
        float[] out = detail;
        for (int i = 0; i < out.length; i++) {
            float m = median[i];
            out[i] = Math.abs(luma[i] - m) > SPECKLE_LEVELS * noise[PlaneOps.level(m)] ? m : luma[i];
        }
        return new Despeckled(out, noise);
    }

    /**
     * Non-local means on the brightness, with the strength set per pixel from
     * its blurred brightness. luma must hold whole numbers 0..255.
     */
    static float[] smoothBrightness(float[] luma, int width, int height, float[] noise) {
        int levels = STRENGTH_BRIGHTNESS.length;
        float[] strengths = new float[levels];
        for (int i = 0; i < levels; i++) {
            strengths[i] = Math.max(1f, STRENGTH * noise[(int) STRENGTH_BRIGHTNESS[i]]);
        }
        float[] blurred = PlaneOps.gaussianBlur(luma, width, height, BRIGHTNESS_SIGMA,
                BRIGHTNESS_RADIUS);
        int patchArea = (2 * PATCH_RADIUS + 1) * (2 * PATCH_RADIUS + 1);
        // A patch's summed squared difference times this factor is its weight's table index.
        float[] factor = blurred;
        for (int i = 0; i < factor.length; i++) {
            float h = PlaneOps.interpolate(blurred[i], STRENGTH_BRIGHTNESS, strengths, levels);
            factor[i] = (float) (WEIGHT_STEPS / (MAX_EXPONENT * patchArea * h * h));
        }

        int pad = SEARCH_RADIUS + PATCH_RADIUS;
        int paddedWidth = width + 2 * pad;
        int paddedHeight = height + 2 * pad;
        int[] padded = new int[paddedWidth * paddedHeight];
        PhotoWorkerPool.parallelRows(paddedWidth, paddedHeight, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int source = PlaneOps.reflect101(y - pad, height) * width;
                for (int x = 0; x < paddedWidth; x++) {
                    padded[y * paddedWidth + x] = PlaneOps.level(luma[source + PlaneOps.reflect101(x - pad, width)]);
                }
            }
        });

        float[] out = new float[luma.length];
        int patchRows = 2 * PATCH_RADIUS + 1;
        int squaresLen = width + 2 * PATCH_RADIUS;

        PhotoWorkerPool.parallelStrips(height, STRIP_ROWS, (y0, rows) -> {
            int[] squares = new int[squaresLen];
            int[] rowSums = new int[(rows + 2 * PATCH_RADIUS) * width];
            int[] patchSums = new int[width];
            float[] weightSum = new float[rows * width];
            float[] valueSum = new float[rows * width];
            for (int dy = -SEARCH_RADIUS; dy <= SEARCH_RADIUS; dy++) {
                for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
                    // Squared differences summed along each row of the patch.
                    for (int r = 0; r < rows + 2 * PATCH_RADIUS; r++) {
                        int py = y0 + r - PATCH_RADIUS + pad;
                        int a = py * paddedWidth + pad - PATCH_RADIUS;
                        int b = (py + dy) * paddedWidth + pad - PATCH_RADIUS + dx;
                        for (int x = 0; x < squares.length; x++) {
                            int d = padded[a + x] - padded[b + x];
                            squares[x] = d * d;
                        }
                        int sum = 0;
                        for (int x = 0; x < patchRows - 1; x++) sum += squares[x];
                        int row = r * width;
                        for (int x = 0; x < width; x++) {
                            sum += squares[x + patchRows - 1];
                            rowSums[row + x] = sum;
                            sum -= squares[x];
                        }
                    }
                    // Then down the patch, sliding one row at a time, and weighted.
                    Arrays.fill(patchSums, 0);
                    for (int r = 0; r < patchRows; r++) {
                        int row = r * width;
                        for (int x = 0; x < width; x++) patchSums[x] += rowSums[row + x];
                    }
                    for (int r = 0; r < rows; r++) {
                        if (r > 0) {
                            int added = (r + patchRows - 1) * width;
                            int removed = (r - 1) * width;
                            for (int x = 0; x < width; x++) {
                                patchSums[x] += rowSums[added + x] - rowSums[removed + x];
                            }
                        }
                        int y = y0 + r;
                        int pixel = y * width;
                        int accumulator = r * width;
                        int candidate = (y + pad + dy) * paddedWidth + pad + dx;
                        for (int x = 0; x < width; x++) {
                            int step = (int) (patchSums[x] * factor[pixel + x]);
                            if (step < WEIGHT_STEPS) {
                                float w = WEIGHTS[step];
                                weightSum[accumulator + x] += w;
                                valueSum[accumulator + x] += w * padded[candidate + x];
                            }
                        }
                    }
                }
            }
            for (int r = 0; r < rows; r++) {
                for (int x = 0; x < width; x++) {
                    int i = r * width + x;
                    out[(y0 + r) * width + x] = valueSum[i] / weightSum[i];
                }
            }
        });
        return out;
    }

    /** Cleans one colour plane at a quarter of the resolution. */
    static float[] smoothColour(float[] colour, int width, int height) {
        int smallWidth = width / COLOUR_SCALE;
        int smallHeight = height / COLOUR_SCALE;
        if (smallWidth < 2 || smallHeight < 2) return colour.clone();
        float[] small = shrink(colour, width, height, smallWidth, smallHeight);
        small = PlaneOps.median3x3(small, smallWidth, smallHeight);
        small = bilateral(small, smallWidth, smallHeight);
        return enlarge(small, smallWidth, smallHeight, width, height);
    }

    /** Averages each block of source pixels into one pixel. */
    private static float[] shrink(float[] plane, int width, int height, int smallWidth,
                                  int smallHeight) {
        float[] out = new float[smallWidth * smallHeight];
        for (int sy = 0; sy < smallHeight; sy++) {
            int top = (int) ((long) sy * height / smallHeight);
            int bottom = (int) ((long) (sy + 1) * height / smallHeight);
            for (int sx = 0; sx < smallWidth; sx++) {
                int left = (int) ((long) sx * width / smallWidth);
                int right = (int) ((long) (sx + 1) * width / smallWidth);
                double sum = 0;
                for (int y = top; y < bottom; y++) {
                    for (int x = left; x < right; x++) sum += plane[y * width + x];
                }
                out[sy * smallWidth + sx] = (float) (sum / ((bottom - top) * (right - left)));
            }
        }
        return out;
    }

    /**
     * Edge-preserving smoothing: each pixel becomes an average of the pixels
     * within BILATERAL_RADIUS, weighted by distance and by how close in value
     * they are. Mirrored at the edges without repeating the edge pixel.
     */
    private static float[] bilateral(float[] plane, int width, int height) {
        int r = BILATERAL_RADIUS;
        int taps = 0;
        int[] dys = new int[(2 * r + 1) * (2 * r + 1)];
        int[] dxs = new int[dys.length];
        float[] spaceWeights = new float[dys.length];
        for (int dy = -r; dy <= r; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                if (dy * dy + dx * dx > r * r) continue;
                dys[taps] = dy;
                dxs[taps] = dx;
                spaceWeights[taps] = (float) Math.exp(-(dy * dy + dx * dx)
                        / (2 * BILATERAL_SPACE_SIGMA * BILATERAL_SPACE_SIGMA));
                taps++;
            }
        }
        float colourScale = (float) (-1 / (2 * BILATERAL_COLOUR_SIGMA * BILATERAL_COLOUR_SIGMA));
        float[] out = new float[plane.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                float centre = plane[y * width + x];
                float sum = 0;
                float weights = 0;
                for (int t = 0; t < taps; t++) {
                    float value = plane[PlaneOps.reflect101(y + dys[t], height) * width
                            + PlaneOps.reflect101(x + dxs[t], width)];
                    float difference = value - centre;
                    float w = spaceWeights[t] * (float) Math.exp(colourScale * difference * difference);
                    sum += w * value;
                    weights += w;
                }
                out[y * width + x] = sum / weights;
            }
        }
        return out;
    }

    /** Bicubic enlargement, sampling at pixel centres and repeating the edge pixels. */
    private static float[] enlarge(float[] small, int smallWidth, int smallHeight, int width,
                                   int height) {
        int[] xIndex = new int[width * 4];
        float[] xWeight = new float[width * 4];
        cubicTaps(smallWidth, width, xIndex, xWeight);
        int[] yIndex = new int[height * 4];
        float[] yWeight = new float[height * 4];
        cubicTaps(smallHeight, height, yIndex, yWeight);

        float[] wide = new float[smallHeight * width];
        for (int sy = 0; sy < smallHeight; sy++) {
            int row = sy * smallWidth;
            for (int x = 0; x < width; x++) {
                float sum = 0;
                for (int k = 0; k < 4; k++) {
                    sum += xWeight[x * 4 + k] * small[row + xIndex[x * 4 + k]];
                }
                wide[sy * width + x] = sum;
            }
        }
        float[] out = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int k = 0; k < 4; k++) {
                float w = yWeight[y * 4 + k];
                int source = yIndex[y * 4 + k] * width;
                int target = y * width;
                for (int x = 0; x < width; x++) out[target + x] += w * wide[source + x];
            }
        }
        return out;
    }

    private static void cubicTaps(int from, int to, int[] index, float[] weight) {
        double scale = (double) from / to;
        for (int i = 0; i < to; i++) {
            double position = (i + 0.5) * scale - 0.5;
            int base = (int) Math.floor(position);
            double t = position - base;
            double[] w = cubicWeights(t);
            for (int k = 0; k < 4; k++) {
                index[i * 4 + k] = Math.max(0, Math.min(from - 1, base - 1 + k));
                weight[i * 4 + k] = (float) w[k];
            }
        }
    }

    private static double[] cubicWeights(double t) {
        double a = CUBIC_A;
        double w0 = ((a * (t + 1) - 5 * a) * (t + 1) + 8 * a) * (t + 1) - 4 * a;
        double w1 = ((a + 2) * t - (a + 3)) * t * t + 1;
        double u = 1 - t;
        double w2 = ((a + 2) * u - (a + 3)) * u * u + 1;
        return new double[] {w0, w1, w2, 1 - w0 - w1 - w2};
    }
}
