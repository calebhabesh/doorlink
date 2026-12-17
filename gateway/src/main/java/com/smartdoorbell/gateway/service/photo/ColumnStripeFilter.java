package com.smartdoorbell.gateway.service.photo;

import java.util.Arrays;

/**
 * Removes the doorbell camera's column stripes from a photo's brightness.
 *
 * <p>The OV5640 adds a small offset to each pixel column, about two pixels
 * wide, that is strongest in shadows and fades in bright areas. Some of it runs
 * the whole height of the photo and some comes in short segments. Each pixel's
 * fine detail is its brightness minus the median of the 25 pixels around it on
 * its row; real edges barely move a median, so this is mostly stripe and grain.
 *
 * <p>The detail is divided by the noise level for its brightness, so that one
 * estimate fits shadows and highlights alike. Each column's stripe is then the
 * average of that scaled detail down the column: first over a long stretch
 * (Gaussian, sigma 48 rows) for the steady part, then over a short one (sigma
 * 4 rows) for the segments. Two kinds of pixel are left out of both
 * averages: those whose detail is more than three noise levels, so a real thin
 * line does not get spread into the area beside it, and those near a strong
 * vertical edge. Beside an edge the 25-pixel median takes in both sides and is
 * pulled a little towards the far side, which down a long edge would look like
 * a stripe and be "corrected" into a faint halo. A pixel counts as near an
 * edge when the average brightness of the 12 pixels to its left and the 12 to
 * its right differ by more than four noise levels. The stripe, scaled back by
 * the noise level, is subtracted at every brightness, edges included.
 *
 * <p>Columns are independent here, so they are worked through in strips to
 * keep the working memory small.
 */
final class ColumnStripeFilter {

    static final int MEDIAN_RADIUS = 12;
    static final float OUTLIER_LEVELS = 3f;
    static final float EDGE_LEVELS = 4f;
    static final double LONG_SIGMA = 48;
    static final double SHORT_SIGMA = 4;
    private static final int STRIP_COLUMNS = 128;
    private static final float MIN_WEIGHT = 1e-3f;

    private ColumnStripeFilter() {}

    /**
     * @param luma brightness in whole numbers 0..255, row by row
     * @return the brightness with the stripes removed (not rounded)
     */
    static float[] clean(float[] luma, int width, int height) {
        float[] median = PlaneOps.horizontalMedian(luma, width, height, MEDIAN_RADIUS);
        float[] detail = new float[luma.length];
        for (int i = 0; i < luma.length; i++) {
            detail[i] = luma[i] - median[i];
        }
        float[] noise = PlaneOps.noiseByBrightness(median, detail);
        float[] sigma = median;
        for (int i = 0; i < sigma.length; i++) {
            sigma[i] = noise[PlaneOps.level(median[i])];
        }
        boolean[] nearEdge = nearVerticalEdge(luma, sigma, width, height);

        int longRadius = (int) (4 * LONG_SIGMA + 0.5);
        int shortRadius = (int) (4 * SHORT_SIGMA + 0.5);
        float[] longKernel = PlaneOps.gaussianKernel(LONG_SIGMA, longRadius);
        float[] shortKernel = PlaneOps.gaussianKernel(SHORT_SIGMA, shortRadius);

        float[] cleaned = new float[luma.length];
        PhotoWorkerPool.parallelStrips(width, STRIP_COLUMNS, (x0, columns) -> {
            int stripSize = columns * height;
            float[] scaled = new float[stripSize];
            float[] weight = new float[stripSize];
            float[] steady = new float[stripSize];
            float[] residual = new float[stripSize];
            float[] stripe = new float[stripSize];
            float[] weighted = new float[stripSize];
            float[] numerator = new float[columns];
            float[] denominator = new float[columns];
            for (int y = 0; y < height; y++) {
                for (int c = 0; c < columns; c++) {
                    int i = y * width + x0 + c;
                    float value = detail[i] / sigma[i];
                    scaled[y * columns + c] = value;
                    weight[y * columns + c] =
                            Math.abs(value) < OUTLIER_LEVELS && !nearEdge[i] ? 1f : 0f;
                }
            }
            estimate(scaled, weight, columns, height, longKernel, shortKernel,
                    steady, residual, stripe, weighted, numerator, denominator);
            subtract(luma, sigma, stripe, cleaned, width, x0, columns, height);
        });
        return cleaned;
    }

    /**
     * Whether the average brightness of the MEDIAN_RADIUS pixels left of each
     * pixel and of those right of it differ by more than EDGE_LEVELS noise
     * levels. Pixels at the photo's sides, with nothing on one side, are not.
     */
    private static boolean[] nearVerticalEdge(float[] luma, float[] sigma, int width,
                                              int height) {
        boolean[] edge = new boolean[luma.length];
        PhotoWorkerPool.parallelRows(width, height, (startY, endY) -> {
            double[] prefix = new double[width + 1];
            for (int y = startY; y < endY; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    prefix[x + 1] = prefix[x] + luma[row + x];
                }
                for (int x = 1; x < width - 1; x++) {
                    int leftFrom = Math.max(0, x - MEDIAN_RADIUS);
                    int rightTo = Math.min(width, x + 1 + MEDIAN_RADIUS);
                    double left = (prefix[x] - prefix[leftFrom]) / (x - leftFrom);
                    double right = (prefix[rightTo] - prefix[x + 1]) / (rightTo - x - 1);
                    edge[row + x] = Math.abs(right - left) > EDGE_LEVELS * sigma[row + x];
                }
            }
        });
        return edge;
    }

    /** The stripe in noise units: the steady part plus the short segments. */
    private static void estimate(float[] scaled, float[] weight, int columns, int height,
                                 float[] longKernel, float[] shortKernel, float[] steady,
                                 float[] residual, float[] stripe, float[] weighted,
                                 float[] numerator, float[] denominator) {
        int size = columns * height;
        smoothDown(scaled, weight, columns, height, longKernel, steady, weighted,
                numerator, denominator);
        for (int i = 0; i < size; i++) {
            residual[i] = scaled[i] - steady[i];
        }
        smoothDown(residual, weight, columns, height, shortKernel, stripe, weighted,
                numerator, denominator);
        for (int i = 0; i < size; i++) {
            stripe[i] += steady[i];
        }
    }

    /**
     * The weighted average of each column down its length, with Gaussian
     * weights; rows past the ends repeat the end row.
     */
    private static void smoothDown(float[] values, float[] weight, int columns, int height,
                                   float[] kernel, float[] out, float[] weighted,
                                   float[] numerator, float[] denominator) {
        int radius = kernel.length / 2;
        int size = columns * height;
        for (int i = 0; i < size; i++) {
            weighted[i] = values[i] * weight[i];
        }
        for (int y = 0; y < height; y++) {
            Arrays.fill(numerator, 0, columns, 0f);
            Arrays.fill(denominator, 0, columns, 0f);
            for (int k = -radius; k <= radius; k++) {
                float g = kernel[k + radius];
                int source = Math.max(0, Math.min(height - 1, y + k)) * columns;
                for (int c = 0; c < columns; c++) {
                    numerator[c] += g * weighted[source + c];
                    denominator[c] += g * weight[source + c];
                }
            }
            int row = y * columns;
            for (int c = 0; c < columns; c++) {
                out[row + c] = numerator[c] / Math.max(denominator[c], MIN_WEIGHT);
            }
        }
    }

    private static void subtract(float[] luma, float[] sigma, float[] stripe, float[] out,
                                 int width, int x0, int columns, int height) {
        for (int y = 0; y < height; y++) {
            for (int c = 0; c < columns; c++) {
                int i = y * width + x0 + c;
                out[i] = luma[i] - stripe[y * columns + c] * sigma[i];
            }
        }
    }
}
