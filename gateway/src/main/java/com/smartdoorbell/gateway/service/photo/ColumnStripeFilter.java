package com.smartdoorbell.gateway.service.photo;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.Arrays;

/**
 * Removes the doorbell camera's column stripes from the dark parts of a photo.
 *
 * <p>In shadows the OV5640 adds a small offset to each pixel column, which shows
 * up as thin coloured vertical lines. The offsets mostly repeat from photo to
 * photo, and bright areas show almost none. For each colour channel and
 * column, this takes the median of the dark pixels' fine detail (pixel minus a
 * 25-pixel horizontal median) as that column's offset, then subtracts it at full
 * strength in dark areas, fading out by mid-grey. Bright areas are not changed.
 *
 * <p>The offset may drift down a column, so it is also estimated per band of
 * rows and blended smoothly between bands. A band may differ from the whole
 * column by at most MAX_BAND_DEVIATION: a dark edge running nearly vertically
 * through one band skews that band's estimate, and without the limit the
 * correction would paint short lines into the lighter area beside the edge.
 *
 * <p>The result also reports how strong the stripes were before and after. The
 * strength is the part of the column pattern that two interleaved sets of rows
 * share, so random grain does not count. The "after" figure is measured on rows
 * the correction did not learn from: it is estimated from the even rows and
 * scored on the odd ones, so it cannot simply measure its own estimate.
 */
public final class ColumnStripeFilter {

    static final int DARK_LUMA = 60;
    static final int FADE_END_LUMA = 110;
    static final int MEDIAN_RADIUS = 12;
    static final int BAND_ROWS = 192;
    static final float MAX_BAND_DEVIATION = 2f;
    static final int MIN_SAMPLES = 20;
    static final int MIN_MEASURED_COLUMNS = 100;
    private static final int DETAIL_RANGE = 64;
    private static final int BINS = 2 * DETAIL_RANGE + 1;
    private static final int CHANNELS = 3;

    /**
     * @param image the cleaned photo, or null when the photo has too little
     *              dark area to measure, in which case it is left as it is
     * @param stripeBefore stripe strength in the original, in 8-bit levels
     * @param stripeAfter stripe strength left after correction, measured on
     *                    rows the correction was not estimated from
     */
    public record Result(BufferedImage image, Double stripeBefore, Double stripeAfter) {
        public boolean changed() {
            return image != null;
        }
    }

    public Result clean(BufferedImage source) {
        BufferedImage original = toBgr(source);
        int width = original.getWidth();
        int height = original.getHeight();
        byte[] pixels = pixels(original);
        float[] luma = luma(pixels, width, height);

        Double before = stripeStrength(pixels, luma, width, height);
        if (before == null) {
            return new Result(null, null, null);
        }

        byte[] heldOut = pixels.clone();
        apply(heldOut, luma, width, height, estimate(pixels, luma, width, height, 0, 2), 1, 2);
        Double after = stripeStrength(heldOut, luma, width, height);

        BufferedImage cleaned = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        byte[] out = pixels(cleaned);
        System.arraycopy(pixels, 0, out, 0, pixels.length);
        apply(out, luma, width, height, estimate(pixels, luma, width, height, 0, 1), 0, 1);
        return new Result(cleaned, before, after);
    }

    private static BufferedImage toBgr(BufferedImage source) {
        BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(),
                BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D graphics = copy.createGraphics();
        try {
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return copy;
    }

    private static byte[] pixels(BufferedImage image) {
        return ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
    }

    private static float[] luma(byte[] pixels, int width, int height) {
        float[] luma = new float[width * height];
        for (int i = 0, p = 0; i < luma.length; i++, p += CHANNELS) {
            luma[i] = 0.114f * (pixels[p] & 0xff) + 0.587f * (pixels[p + 1] & 0xff)
                    + 0.299f * (pixels[p + 2] & 0xff);
        }
        return luma;
    }

    private static int[] rowBands(int height) {
        int bands = Math.max(1, height / BAND_ROWS);
        int[] bandOfRow = new int[height];
        for (int band = 0; band < bands; band++) {
            int start = (int) ((long) band * height / bands);
            int end = (int) ((long) (band + 1) * height / bands);
            Arrays.fill(bandOfRow, start, end, band);
        }
        return bandOfRow;
    }

    /**
     * Each column's offset per band of rows and channel, learned from the rows
     * firstRow, firstRow + rowStep, ... Columns with too few dark pixels in a
     * band fall back to the whole photo, then to no correction.
     */
    private static float[][][] estimate(byte[] pixels, float[] luma, int width, int height,
                                        int firstRow, int rowStep) {
        int[] bandOfRow = rowBands(height);
        int bands = bandOfRow[height - 1] + 1;
        float[][][] profile = new float[bands][CHANNELS][width];
        int[] bandHistogram = new int[width * CHANNELS * BINS];
        int[] wholeHistogram = new int[width * CHANNELS * BINS];
        int[] detail = new int[width];
        int[] window = new int[256];

        int y = firstRow;
        for (int band = 0; band < bands; band++) {
            Arrays.fill(bandHistogram, 0);
            for (; y < height && bandOfRow[y] == band; y += rowStep) {
                if (!hasDarkPixel(luma, width, y)) continue;
                for (int channel = 0; channel < CHANNELS; channel++) {
                    rowDetail(pixels, width, y, channel, detail, window);
                    for (int x = 0, i = y * width; x < width; x++, i++) {
                        if (luma[i] < DARK_LUMA) {
                            int bin = (x * CHANNELS + channel) * BINS + clampToBin(detail[x]);
                            bandHistogram[bin]++;
                            wholeHistogram[bin]++;
                        }
                    }
                }
            }
            for (int channel = 0; channel < CHANNELS; channel++) {
                for (int x = 0; x < width; x++) {
                    profile[band][channel][x] =
                            median(bandHistogram, (x * CHANNELS + channel) * BINS);
                }
            }
        }

        for (int channel = 0; channel < CHANNELS; channel++) {
            for (int x = 0; x < width; x++) {
                float whole = median(wholeHistogram, (x * CHANNELS + channel) * BINS);
                if (Float.isNaN(whole)) whole = 0f;
                for (int band = 0; band < bands; band++) {
                    float own = profile[band][channel][x];
                    profile[band][channel][x] = Float.isNaN(own) ? whole
                            : whole + Math.max(-MAX_BAND_DEVIATION,
                                    Math.min(MAX_BAND_DEVIATION, own - whole));
                }
            }
        }
        return profile;
    }

    /**
     * Subtracts the profile from rows firstRow, firstRow + rowStep, ...,
     * blending linearly between the centres of neighbouring bands.
     */
    private static void apply(byte[] pixels, float[] luma, int width, int height,
                              float[][][] profile, int firstRow, int rowStep) {
        int bands = profile.length;
        float fade = FADE_END_LUMA - DARK_LUMA;
        float[][] offsets = new float[CHANNELS][width];
        for (int y = firstRow; y < height; y += rowStep) {
            float position = Math.max(0f, (y + 0.5f) * bands / height - 0.5f);
            int upper = Math.min(bands - 1, (int) position);
            int lower = Math.min(bands - 1, upper + 1);
            float share = Math.min(1f, position - upper);
            for (int channel = 0; channel < CHANNELS; channel++) {
                float[] from = profile[upper][channel];
                float[] to = profile[lower][channel];
                for (int x = 0; x < width; x++) {
                    offsets[channel][x] = from[x] + share * (to[x] - from[x]);
                }
            }
            for (int x = 0, i = y * width; x < width; x++, i++) {
                float brightness = luma[i];
                if (brightness >= FADE_END_LUMA) continue;
                float weight = Math.min(1f, (FADE_END_LUMA - brightness) / fade);
                int p = i * CHANNELS;
                for (int channel = 0; channel < CHANNELS; channel++) {
                    int value = Math.round((pixels[p + channel] & 0xff)
                            - weight * offsets[channel][x]);
                    pixels[p + channel] = (byte) Math.max(0, Math.min(255, value));
                }
            }
        }
    }

    /**
     * Stripe strength in 8-bit levels: the square root of the covariance,
     * across columns, between the column offsets of rows 1, 5, 9, ... and rows
     * 3, 7, 11, ..., averaged over the channels. Random grain differs between
     * the two sets of rows and cancels out; a fixed column pattern does not.
     * Null when too few columns have enough dark pixels to measure.
     */
    private static Double stripeStrength(byte[] pixels, float[] luma, int width, int height) {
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
