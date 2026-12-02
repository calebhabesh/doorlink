package com.smartdoorbell.gateway.service.photo;

import java.util.Arrays;

/**
 * Measures how strong the camera's column stripes are in the dark parts of a
 * photo, in 8-bit levels.
 *
 * <p>For each colour channel and column, a column's offset is the median of
 * its dark pixels' fine detail (pixel minus the median of the 25 pixels around
 * it on its row). The strength is the square root of the covariance, across
 * columns, between the offsets measured on rows 1, 5, 9, ... and on rows 3, 7,
 * 11, ..., averaged over the channels. Random grain differs between the two
 * sets of rows and cancels out; a fixed column pattern does not. Only odd rows
 * are read, so a correction learned from the even rows can be scored here on
 * rows it did not learn from.
 */
final class StripeMetric {

    static final int DARK_LUMA = 60;
    static final int MEDIAN_RADIUS = 12;
    static final int MIN_SAMPLES = 20;
    static final int MIN_MEASURED_COLUMNS = 100;
    private static final int DETAIL_RANGE = 64;
    private static final int BINS = 2 * DETAIL_RANGE + 1;
    private static final int CHANNELS = 3;

    private StripeMetric() {}

    /**
     * @param pixels 8-bit pixels, three channels per pixel
     * @param luma the brightness that decides which pixels are dark
     * @return the stripe strength, or null when too few columns have enough
     *         dark pixels to measure
     */
    static Double strength(byte[] pixels, float[] luma, int width, int height) {
        int[] first = new int[width * CHANNELS * BINS];
        int[] second = new int[width * CHANNELS * BINS];
        int[] detail = new int[width];
        int[] window = new int[256];
        for (int y = 1; y < height; y += 2) {
            if (!hasDarkPixel(luma, width, y)) continue;
            int[] histogram = (y & 3) == 1 ? first : second;
            for (int channel = 0; channel < CHANNELS; channel++) {
                rowDetail(pixels, width, y, channel, detail, window);
                for (int x = 0, i = y * width; x < width; x++, i++) {
                    if (luma[i] < DARK_LUMA) {
                        histogram[(x * CHANNELS + channel) * BINS + clampToBin(detail[x])]++;
                    }
                }
            }
        }

        double covarianceSum = 0;
        for (int channel = 0; channel < CHANNELS; channel++) {
            double[] a = new double[width];
            double[] b = new double[width];
            int n = 0;
            for (int x = 0; x < width; x++) {
                int offset = (x * CHANNELS + channel) * BINS;
                float fromFirst = median(first, offset);
                float fromSecond = median(second, offset);
                if (Float.isNaN(fromFirst) || Float.isNaN(fromSecond)) continue;
                a[n] = fromFirst;
                b[n] = fromSecond;
                n++;
            }
            if (n < MIN_MEASURED_COLUMNS) return null;
            covarianceSum += covariance(a, b, n);
        }
        return Math.sqrt(Math.max(0, covarianceSum / CHANNELS));
    }

    private static double covariance(double[] a, double[] b, int n) {
        double meanA = 0;
        double meanB = 0;
        for (int i = 0; i < n; i++) {
            meanA += a[i];
            meanB += b[i];
        }
        meanA /= n;
        meanB /= n;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += (a[i] - meanA) * (b[i] - meanB);
        }
        return sum / (n - 1);
    }

    private static boolean hasDarkPixel(float[] luma, int width, int y) {
        for (int x = 0, i = y * width; x < width; x++, i++) {
            if (luma[i] < DARK_LUMA) return true;
        }
        return false;
    }

    /**
     * Each pixel of one row and channel minus the median of the pixels within
     * MEDIAN_RADIUS of it on that row, using a sliding histogram that keeps the
     * running median (Huang's method). The window is cut short at the edges.
     */
    private static void rowDetail(byte[] pixels, int width, int y, int channel,
                                  int[] detail, int[] window) {
        Arrays.fill(window, 0);
        int base = y * width * CHANNELS + channel;
        int low = 0;
        int high = -1;
        int count = 0;
        int median = 0;
        int below = 0;
        for (int x = 0; x < width; x++) {
            int newHigh = Math.min(width - 1, x + MEDIAN_RADIUS);
            int newLow = Math.max(0, x - MEDIAN_RADIUS);
            while (high < newHigh) {
                high++;
                int value = pixels[base + high * CHANNELS] & 0xff;
                window[value]++;
                if (value < median) below++;
                count++;
            }
            while (low < newLow) {
                int value = pixels[base + low * CHANNELS] & 0xff;
                window[value]--;
                if (value < median) below--;
                low++;
                count--;
            }
            int target = (count - 1) / 2;
            while (below > target) {
                median--;
                below -= window[median];
            }
            while (below + window[median] <= target) {
                below += window[median];
                median++;
            }
            detail[x] = (pixels[base + x * CHANNELS] & 0xff) - median;
        }
    }

    private static int clampToBin(int detail) {
        return Math.max(-DETAIL_RANGE, Math.min(DETAIL_RANGE, detail)) + DETAIL_RANGE;
    }

    /** Median of one histogram of detail values, or NaN below MIN_SAMPLES. */
    private static float median(int[] histogram, int offset) {
        int total = 0;
        for (int bin = 0; bin < BINS; bin++) total += histogram[offset + bin];
        if (total < MIN_SAMPLES) return Float.NaN;
        int lower = valueAt(histogram, offset, (total - 1) / 2);
        int upper = total % 2 == 1 ? lower : valueAt(histogram, offset, total / 2);
        return (lower + upper) / 2f;
    }

    private static int valueAt(int[] histogram, int offset, int index) {
        int seen = 0;
        for (int bin = 0; bin < BINS; bin++) {
            seen += histogram[offset + bin];
            if (seen > index) return bin - DETAIL_RANGE;
        }
        return DETAIL_RANGE;
    }
}
