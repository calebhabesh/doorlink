package com.smartdoorbell.gateway.service.photo;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.Arrays;

/**
 * Unmodified single-threaded reference implementation of {@link PhotoDenoiser},
 * {@link ColumnStripeFilter}, {@link GrainFilter}, and {@link PlaneOps}, used
 * by regression tests to verify exact bit-for-bit parity and wall-clock speedup.
 */
final class SingleThreadedPhotoDenoiserReference {

    private static final int CHANNELS = 3;

    PhotoDenoiser.Result clean(BufferedImage source) {
        BufferedImage original = toBgr(source);
        int width = original.getWidth();
        int height = original.getHeight();
        byte[] pixels = ((DataBufferByte) original.getRaster().getDataBuffer()).getData();
        int size = width * height;

        float[] luma = new float[size];
        float[] red = new float[size];
        float[] blue = new float[size];
        for (int i = 0, p = 0; i < size; i++, p += CHANNELS) {
            float b = pixels[p] & 0xff;
            float g = pixels[p + 1] & 0xff;
            float r = pixels[p + 2] & 0xff;
            float y = 0.299f * r + 0.587f * g + 0.114f * b;
            luma[i] = y;
            red[i] = (r - y) * 0.713f + 128f;
            blue[i] = (b - y) * 0.564f + 128f;
        }

        Double before = StripeMetric.strength(pixels, luma, width, height);
        float[] whole = new float[size];
        for (int i = 0; i < size; i++) {
            whole[i] = RefPlaneOps.level(luma[i]);
        }
        float[] destriped = RefColumnStripeFilter.clean(whole, width, height);
        for (int i = 0; i < size; i++) {
            destriped[i] = RefPlaneOps.level(destriped[i]);
        }
        RefGrainFilter.Despeckled despeckled = RefGrainFilter.despeckle(destriped, width, height);
        float[] smoothLuma = RefGrainFilter.smoothBrightness(despeckled.luma(), width, height,
                despeckled.noise());
        float[] smoothRed = RefGrainFilter.smoothColour(red, width, height);
        float[] smoothBlue = RefGrainFilter.smoothColour(blue, width, height);

        BufferedImage cleaned = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        byte[] cleanedPixels = ((DataBufferByte) cleaned.getRaster().getDataBuffer()).getData();
        writePixels(smoothLuma, smoothRed, smoothBlue, cleanedPixels);
        Double after = before == null ? null
                : StripeMetric.strength(cleanedPixels, luma, width, height);
        return new PhotoDenoiser.Result(cleaned, before, after);
    }

    private static void writePixels(float[] luma, float[] red, float[] blue, byte[] pixels) {
        for (int i = 0, p = 0; i < luma.length; i++, p += CHANNELS) {
            float y = luma[i];
            float cr = red[i] - 128f;
            float cb = blue[i] - 128f;
            pixels[p] = (byte) RefPlaneOps.level(y + 1.773f * cb);
            pixels[p + 1] = (byte) RefPlaneOps.level(y - 0.714f * cr - 0.344f * cb);
            pixels[p + 2] = (byte) RefPlaneOps.level(y + 1.403f * cr);
        }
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

    static final class RefColumnStripeFilter {
        static final int MEDIAN_RADIUS = 12;
        static final float OUTLIER_LEVELS = 3f;
        static final float EDGE_LEVELS = 4f;
        static final double LONG_SIGMA = 48;
        static final double SHORT_SIGMA = 4;
        private static final int STRIP_COLUMNS = 128;
        private static final float MIN_WEIGHT = 1e-3f;

        static float[] clean(float[] luma, int width, int height) {
            float[] median = RefPlaneOps.horizontalMedian(luma, width, height, MEDIAN_RADIUS);
            float[] detail = new float[luma.length];
            for (int i = 0; i < luma.length; i++) {
                detail[i] = luma[i] - median[i];
            }
            float[] noise = RefPlaneOps.noiseByBrightness(median, detail);
            float[] sigma = median;
            for (int i = 0; i < sigma.length; i++) {
                sigma[i] = noise[RefPlaneOps.level(median[i])];
            }
            boolean[] nearEdge = nearVerticalEdge(luma, sigma, width, height);

            int longRadius = (int) (4 * LONG_SIGMA + 0.5);
            int shortRadius = (int) (4 * SHORT_SIGMA + 0.5);
            float[] longKernel = RefPlaneOps.gaussianKernel(LONG_SIGMA, longRadius);
            float[] shortKernel = RefPlaneOps.gaussianKernel(SHORT_SIGMA, shortRadius);

            int stripSize = Math.min(STRIP_COLUMNS, width) * height;
            float[] scaled = new float[stripSize];
            float[] weight = new float[stripSize];
            float[] steady = new float[stripSize];
            float[] residual = new float[stripSize];
            float[] stripe = new float[stripSize];
            float[] weighted = new float[stripSize];
            float[] numerator = new float[STRIP_COLUMNS];
            float[] denominator = new float[STRIP_COLUMNS];

            float[] cleaned = new float[luma.length];
            for (int x0 = 0; x0 < width; x0 += STRIP_COLUMNS) {
                int columns = Math.min(STRIP_COLUMNS, width - x0);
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
            }
            return cleaned;
        }

        private static boolean[] nearVerticalEdge(float[] luma, float[] sigma, int width,
                                                  int height) {
            boolean[] edge = new boolean[luma.length];
            double[] prefix = new double[width + 1];
            for (int y = 0; y < height; y++) {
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
            return edge;
        }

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

    static final class RefGrainFilter {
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

        record Despeckled(float[] luma, float[] noise) {}

        static Despeckled despeckle(float[] luma, int width, int height) {
            float[] median = RefPlaneOps.median3x3(luma, width, height);
            float[] detail = RefPlaneOps.horizontalMedian(luma, width, height, DETAIL_RADIUS);
            for (int i = 0; i < detail.length; i++) {
                detail[i] = luma[i] - detail[i];
            }
            float[] noise = RefPlaneOps.noiseByBrightness(median, detail);
            float[] out = detail;
            for (int i = 0; i < out.length; i++) {
                float m = median[i];
                out[i] = Math.abs(luma[i] - m) > SPECKLE_LEVELS * noise[RefPlaneOps.level(m)] ? m : luma[i];
            }
            return new Despeckled(out, noise);
        }

        static float[] smoothBrightness(float[] luma, int width, int height, float[] noise) {
            int levels = STRENGTH_BRIGHTNESS.length;
            float[] strengths = new float[levels];
            for (int i = 0; i < levels; i++) {
                strengths[i] = Math.max(1f, STRENGTH * noise[(int) STRENGTH_BRIGHTNESS[i]]);
            }
            float[] blurred = RefPlaneOps.gaussianBlur(luma, width, height, BRIGHTNESS_SIGMA,
                    BRIGHTNESS_RADIUS);
            int patchArea = (2 * PATCH_RADIUS + 1) * (2 * PATCH_RADIUS + 1);
            float[] factor = blurred;
            for (int i = 0; i < factor.length; i++) {
                float h = RefPlaneOps.interpolate(blurred[i], STRENGTH_BRIGHTNESS, strengths, levels);
                factor[i] = (float) (WEIGHT_STEPS / (MAX_EXPONENT * patchArea * h * h));
            }

            int pad = SEARCH_RADIUS + PATCH_RADIUS;
            int paddedWidth = width + 2 * pad;
            int paddedHeight = height + 2 * pad;
            int[] padded = new int[paddedWidth * paddedHeight];
            for (int y = 0; y < paddedHeight; y++) {
                int source = RefPlaneOps.reflect101(y - pad, height) * width;
                for (int x = 0; x < paddedWidth; x++) {
                    padded[y * paddedWidth + x] = RefPlaneOps.level(luma[source + RefPlaneOps.reflect101(x - pad, width)]);
                }
            }

            float[] out = new float[luma.length];
            int patchRows = 2 * PATCH_RADIUS + 1;
            int[] squares = new int[width + 2 * PATCH_RADIUS];
            int[] rowSums = new int[(STRIP_ROWS + 2 * PATCH_RADIUS) * width];
            int[] patchSums = new int[width];
            float[] weightSum = new float[STRIP_ROWS * width];
            float[] valueSum = new float[STRIP_ROWS * width];

            for (int y0 = 0; y0 < height; y0 += STRIP_ROWS) {
                int rows = Math.min(STRIP_ROWS, height - y0);
                Arrays.fill(weightSum, 0f);
                Arrays.fill(valueSum, 0f);
                for (int dy = -SEARCH_RADIUS; dy <= SEARCH_RADIUS; dy++) {
                    for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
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
            }
            return out;
        }

        static float[] smoothColour(float[] colour, int width, int height) {
            int smallWidth = width / COLOUR_SCALE;
            int smallHeight = height / COLOUR_SCALE;
            if (smallWidth < 2 || smallHeight < 2) return colour.clone();
            float[] small = shrink(colour, width, height, smallWidth, smallHeight);
            small = RefPlaneOps.median3x3(small, smallWidth, smallHeight);
            small = bilateral(small, smallWidth, smallHeight);
            return enlarge(small, smallWidth, smallHeight, width, height);
        }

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
                        float value = plane[RefPlaneOps.reflect101(y + dys[t], height) * width
                                + RefPlaneOps.reflect101(x + dxs[t], width)];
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

    static final class RefPlaneOps {
        static final int MIN_BAND_PIXELS = 2000;
        static final float MIN_SIGMA = 0.3f;
        private static final int BAND_LEVELS = 16;
        private static final float MAD_TO_SIGMA = 1.4826f;

        static int level(float value) {
            return Math.max(0, Math.min(255, Math.round(value)));
        }

        static int reflect(int i, int n) {
            if (n == 1) return 0;
            while (i < 0 || i >= n) {
                i = i < 0 ? -i - 1 : 2 * n - i - 1;
            }
            return i;
        }

        static int reflect101(int i, int n) {
            if (n == 1) return 0;
            while (i < 0 || i >= n) {
                i = i < 0 ? -i : 2 * n - i - 2;
            }
            return i;
        }

        static float[] horizontalMedian(float[] plane, int width, int height, int radius) {
            float[] out = new float[plane.length];
            int[] histogram = new int[256];
            int target = radius;
            for (int y = 0; y < height; y++) {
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
            return out;
        }

        static float[] median3x3(float[] plane, int width, int height) {
            float[] out = new float[plane.length];
            float[] v = new float[9];
            for (int y = 0; y < height; y++) {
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
            return out;
        }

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

        static float interpolate(float x, float[] xs, float[] ys, int n) {
            if (x <= xs[0]) return ys[0];
            if (x >= xs[n - 1]) return ys[n - 1];
            int i = 1;
            while (xs[i] < x) i++;
            float share = (x - xs[i - 1]) / (xs[i] - xs[i - 1]);
            return ys[i - 1] + share * (ys[i] - ys[i - 1]);
        }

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

        static float[] gaussianBlur(float[] plane, int width, int height, double sigma, int radius) {
            float[] kernel = gaussianKernel(sigma, radius);
            float[] across = new float[plane.length];
            for (int y = 0; y < height; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    float sum = 0;
                    for (int k = -radius; k <= radius; k++) {
                        sum += kernel[k + radius] * plane[row + reflect101(x + k, width)];
                    }
                    across[row + x] = sum;
                }
            }
            float[] out = new float[plane.length];
            float[] sums = new float[width];
            for (int y = 0; y < height; y++) {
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
            return out;
        }
    }
}
