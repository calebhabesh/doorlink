package com.smartdoorbell.gateway.service.photo;

import java.util.Arrays;

/**
 * Small image operations on one channel ("plane") stored row by row in a
 * float array, shared by the photo cleanup filters.
 */
final class PlaneOps {

    /** Bands of brightness with fewer pixels than this do not count towards the noise level. */
    static final int MIN_BAND_PIXELS = 2000;
    static final float MIN_SIGMA = 0.3f;
    private static final int BAND_LEVELS = 16;
    /** Turns a median absolute deviation into a standard deviation for Gaussian noise. */
    private static final float MAD_TO_SIGMA = 1.4826f;

    private PlaneOps() {}

    /** An 8-bit level for a plane value. */
    static int level(float value) {
        return Math.max(0, Math.min(255, Math.round(value)));
    }

    /** Mirrors an index into 0..n-1, repeating the edge pixel: d c b a | a b c d | d c b a. */
    static int reflect(int i, int n) {
        if (n == 1) return 0;
        while (i < 0 || i >= n) {
            i = i < 0 ? -i - 1 : 2 * n - i - 1;
        }
        return i;
    }

    /** Mirrors an index into 0..n-1 without repeating the edge pixel: c b | a b c d | c b. */
    static int reflect101(int i, int n) {
        if (n == 1) return 0;
        while (i < 0 || i >= n) {
            i = i < 0 ? -i : 2 * n - i - 2;
        }
        return i;
    }

    /**
     * The median of each pixel's horizontal neighbourhood (radius pixels each
     * side, mirrored at the edges), for planes of whole numbers 0..255. Uses a
     * sliding histogram that keeps the running median (Huang's method).
     */
    static float[] horizontalMedian(float[] plane, int width, int height, int radius) {
        float[] out = new float[plane.length];
        int target = radius;
        PhotoWorkerPool.parallelRows(width, height, (startY, endY) -> {
            int[] histogram = new int[256];
            for (int y = startY; y < endY; y++) {
                int row = y * width;
                Arrays.fill(histogram, 0);
                for (int k = -radius; k <= radius; k++) {
                    histogram[level(plane[row + reflect(k, width)])]++;
                }
                int median = 0;
                int below = 0;
                for (int x = 0; x < width; x++) {
                    if (x > 0) {
                        int added = level(plane[row + reflect(x + radius, width)]);
                        int removed = level(plane[row + reflect(x - radius - 1, width)]);
                        histogram[added]++;
                        if (added < median) below++;
                        histogram[removed]--;
                        if (removed < median) below--;
                    }
                    while (below > target) {
                        median--;
                        below -= histogram[median];
                    }
                    while (below + histogram[median] <= target) {
                        below += histogram[median];
                        median++;
                    }
                    out[row + x] = median;
                }
            }
        });
        return out;
    }

    /** The median of each pixel's 3x3 neighbourhood, mirrored at the edges. */
    static float[] median3x3(float[] plane, int width, int height) {
        float[] out = new float[plane.length];
        PhotoWorkerPool.parallelRows(width, height, (startY, endY) -> {
            float[] v = new float[9];
            for (int y = startY; y < endY; y++) {
                int up = reflect(y - 1, height) * width;
                int mid = y * width;
                int down = reflect(y + 1, height) * width;
                for (int x = 0; x < width; x++) {
                    int left = reflect(x - 1, width);
                    int right = reflect(x + 1, width);
                    v[0] = plane[up + left];
                    v[1] = plane[up + x];
                    v[2] = plane[up + right];
                    v[3] = plane[mid + left];
                    v[4] = plane[mid + x];
                    v[5] = plane[mid + right];
                    v[6] = plane[down + left];
                    v[7] = plane[down + x];
                    v[8] = plane[down + right];
                    out[mid + x] = medianOf9(v);
                }
            }
        });
        return out;
    }

    /** Median of nine values by a fixed network of compare-and-swaps. */
    private static float medianOf9(float[] p) {
        sort(p, 1, 2); sort(p, 4, 5); sort(p, 7, 8);
        sort(p, 0, 1); sort(p, 3, 4); sort(p, 6, 7);
        sort(p, 1, 2); sort(p, 4, 5); sort(p, 7, 8);
        sort(p, 0, 3); sort(p, 5, 8); sort(p, 4, 7);
        sort(p, 3, 6); sort(p, 1, 4); sort(p, 2, 5);
        sort(p, 4, 7); sort(p, 4, 2); sort(p, 6, 4);
        sort(p, 4, 2);
        return p[4];
    }

    private static void sort(float[] p, int a, int b) {
        if (p[a] > p[b]) {
            float t = p[a];
            p[a] = p[b];
            p[b] = t;
        }
    }

    /**
     * How strong the noise is at each brightness 0..255. For every band of 16
     * levels of the guide plane with enough pixels, the noise is the robust
     * standard deviation of the detail plane there (1.4826 times the median
     * absolute value). Levels between bands are interpolated, levels beyond the
     * first and last band take that band's value, and nothing is below MIN_SIGMA.
     * Both planes must hold whole numbers, so at low noise the result moves in
     * steps of about 0.74 (half of 1.4826); a standard deviation of 2 reads as
     * about 1.5.
     */
    static float[] noiseByBrightness(float[] guide, float[] detail) {
        int bands = 256 / BAND_LEVELS;
        int[][] histograms = new int[bands][256];
        int[] counts = new int[bands];
        int[] all = new int[256];
        for (int i = 0; i < guide.length; i++) {
            int band = level(guide[i]) / BAND_LEVELS;
            int size = Math.min(255, Math.round(Math.abs(detail[i])));
            histograms[band][size]++;
            counts[band]++;
            all[size]++;
        }
        float[] centres = new float[bands];
        float[] sigmas = new float[bands];
        int measured = 0;
        for (int band = 0; band < bands; band++) {
            if (counts[band] > MIN_BAND_PIXELS) {
                centres[measured] = band * BAND_LEVELS + BAND_LEVELS / 2f;
                sigmas[measured] = MAD_TO_SIGMA * histogramMedian(histograms[band], counts[band]);
                measured++;
            }
        }
        float[] lut = new float[256];
        if (measured == 0) {
            float sigma = guide.length == 0 ? 1f : MAD_TO_SIGMA * histogramMedian(all, guide.length);
            Arrays.fill(lut, Math.max(MIN_SIGMA, sigma));
            return lut;
        }
        for (int value = 0; value < 256; value++) {
            lut[value] = Math.max(MIN_SIGMA, interpolate(value, centres, sigmas, measured));
        }
        return lut;
    }

    /** The median of a histogram of whole numbers, averaging the middle two for an even count. */
    private static float histogramMedian(int[] histogram, int count) {
        int lower = valueAt(histogram, (count - 1) / 2);
        int upper = count % 2 == 1 ? lower : valueAt(histogram, count / 2);
        return (lower + upper) / 2f;
    }

    private static int valueAt(int[] histogram, int index) {
        int seen = 0;
        for (int value = 0; value < histogram.length; value++) {
            seen += histogram[value];
            if (seen > index) return value;
        }
        return histogram.length - 1;
    }

    /** Piecewise-linear interpolation through the first n points, flat beyond the ends. */
    static float interpolate(float x, float[] xs, float[] ys, int n) {
        if (x <= xs[0]) return ys[0];
        if (x >= xs[n - 1]) return ys[n - 1];
        int i = 1;
        while (xs[i] < x) i++;
        float share = (x - xs[i - 1]) / (xs[i] - xs[i - 1]);
        return ys[i - 1] + share * (ys[i] - ys[i - 1]);
    }

    /** Normalised Gaussian weights for offsets -radius..radius. */
    static float[] gaussianKernel(double sigma, int radius) {
        float[] kernel = new float[2 * radius + 1];
        double sum = 0;
        for (int k = -radius; k <= radius; k++) {
            sum += Math.exp(-0.5 * k * k / (sigma * sigma));
        }
        for (int k = -radius; k <= radius; k++) {
            kernel[k + radius] = (float) (Math.exp(-0.5 * k * k / (sigma * sigma)) / sum);
        }
        return kernel;
    }

    /** A Gaussian blur, mirrored at the edges without repeating the edge pixel. */
    static float[] gaussianBlur(float[] plane, int width, int height, double sigma, int radius) {
        float[] kernel = gaussianKernel(sigma, radius);
        float[] across = new float[plane.length];
        PhotoWorkerPool.parallelRows(width, height, (startY, endY) -> {
            for (int y = startY; y < endY; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    float sum = 0;
                    for (int k = -radius; k <= radius; k++) {
                        sum += kernel[k + radius] * plane[row + reflect101(x + k, width)];
                    }
                    across[row + x] = sum;
                }
            }
        });
        float[] out = new float[plane.length];
        PhotoWorkerPool.parallelRows(width, height, (startY, endY) -> {
            float[] sums = new float[width];
            for (int y = startY; y < endY; y++) {
                Arrays.fill(sums, 0f);
                for (int k = -radius; k <= radius; k++) {
                    float weight = kernel[k + radius];
                    int source = reflect101(y + k, height) * width;
                    for (int x = 0; x < width; x++) {
                        sums[x] += weight * across[source + x];
                    }
                }
                System.arraycopy(sums, 0, out, y * width, width);
            }
        });
        return out;
    }
}
