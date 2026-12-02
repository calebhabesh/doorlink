package com.smartdoorbell.gateway.service.photo;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhotoDenoiserTest {

    private final PhotoDenoiser denoiser = new PhotoDenoiser();

    @Test
    void removesColumnStripesFromDarkAreas() {
        BufferedImage photo = StripedPhotos.darkWithColumnStripes(1);

        PhotoDenoiser.Result result = denoiser.clean(photo);

        assertTrue(result.stripeBefore() > 2, "stripes measured: " + result.stripeBefore());
        assertTrue(result.stripeAfter() < 0.15 * result.stripeBefore(),
                result.stripeBefore() + " -> " + result.stripeAfter());
        int darkTo = StripedPhotos.BRIGHT_FROM_X - 20;
        double thinBefore = columnMeanSpread(photo, 0, darkTo, true);
        double thinAfter = columnMeanSpread(result.image(), 0, darkTo, true);
        assertTrue(thinAfter < 0.1 * thinBefore, thinBefore + " -> " + thinAfter);
        // Column patterns wider than the filter's 25-pixel view look like
        // shading in the scene and are only partly removed.
        double allBefore = columnMeanSpread(photo, 0, darkTo, false);
        double allAfter = columnMeanSpread(result.image(), 0, darkTo, false);
        assertTrue(allAfter < 0.3 * allBefore, allBefore + " -> " + allAfter);
    }

    @Test
    void removesGrain() {
        BufferedImage photo = StripedPhotos.flatWithGrain(new int[] {40, 40, 40}, 5, 4);

        BufferedImage cleaned = denoiser.clean(photo).image();

        double before = pixelSpread(photo);
        double after = pixelSpread(cleaned);
        assertTrue(after < before / 3, before + " -> " + after);
    }

    @Test
    void keepsTheOverallBrightnessAndColour() {
        int[] colour = {120, 90, 60};
        BufferedImage photo = StripedPhotos.flatWithGrain(colour, 4, 5);

        BufferedImage cleaned = denoiser.clean(photo).image();

        for (int channel = 0; channel < 3; channel++) {
            assertEquals(mean(photo, channel), mean(cleaned, channel), 1.0,
                    "channel " + channel);
        }
    }

    @Test
    void keepsAFlatBrightAreaAsItWas() {
        BufferedImage photo = StripedPhotos.darkWithColumnStripes(2);

        BufferedImage cleaned = denoiser.clean(photo).image();

        for (int y = 0; y < StripedPhotos.HEIGHT; y++) {
            for (int x = StripedPhotos.BRIGHT_FROM_X; x < StripedPhotos.WIDTH; x++) {
                int[] now = cleaned.getRaster().getPixel(x, y, (int[]) null);
                for (int channel = 0; channel < 3; channel++) {
                    assertEquals(StripedPhotos.BRIGHT, now[channel], 1,
                            "pixel " + x + "," + y);
                }
            }
        }
    }

    /* A vertical edge between dark and light stays a sharp step. */
    @Test
    void keepsEdgesSharp() {
        int edge = 320;
        Random grain = new Random(6);
        BufferedImage photo = new BufferedImage(StripedPhotos.WIDTH, StripedPhotos.HEIGHT,
                BufferedImage.TYPE_3BYTE_BGR);
        for (int y = 0; y < StripedPhotos.HEIGHT; y++) {
            for (int x = 0; x < StripedPhotos.WIDTH; x++) {
                int value = StripedPhotos.clamp((x < edge ? 30 : 150)
                        + (int) Math.round(grain.nextGaussian() * 3));
                photo.getRaster().setPixel(x, y, new int[] {value, value, value});
            }
        }

        BufferedImage cleaned = denoiser.clean(photo).image();

        assertEquals(30, columnMean(cleaned, edge - 2), 3);
        assertEquals(30, columnMean(cleaned, edge - 1), 5);
        assertEquals(150, columnMean(cleaned, edge), 5);
        assertEquals(150, columnMean(cleaned, edge + 1), 3);
    }

    /*
     * A thin dark bar in front of a grey wall must not be smeared or painted
     * into the wall beside it.
     */
    @Test
    void doesNotDrawLinesBesideADarkEdge() {
        int barFrom = 300;
        int barTo = 306;
        Random grain = new Random(3);
        BufferedImage photo = new BufferedImage(StripedPhotos.WIDTH, StripedPhotos.HEIGHT,
                BufferedImage.TYPE_3BYTE_BGR);
        for (int y = 0; y < StripedPhotos.HEIGHT; y++) {
            for (int x = 0; x < StripedPhotos.WIDTH; x++) {
                boolean bar = x >= barFrom && x < barTo && y >= 20 && y < 150;
                boolean floor = y >= 250;
                int level = bar || floor ? StripedPhotos.DARK : 90;
                int value = StripedPhotos.clamp(level + (floor
                        ? (int) Math.round(grain.nextGaussian() * 2) : 0));
                photo.getRaster().setPixel(x, y, new int[] {value, value, value});
            }
        }

        BufferedImage cleaned = denoiser.clean(photo).image();

        int worst = 0;
        for (int y = 0; y < 240; y++) {
            for (int x = barFrom - 20; x < barTo + 20; x++) {
                boolean bar = x >= barFrom && x < barTo && y >= 20 && y < 150;
                if (bar) continue;
                int[] was = photo.getRaster().getPixel(x, y, (int[]) null);
                int[] now = cleaned.getRaster().getPixel(x, y, (int[]) null);
                for (int channel = 0; channel < 3; channel++) {
                    worst = Math.max(worst, Math.abs(now[channel] - was[channel]));
                }
            }
        }
        assertTrue(worst <= 2, "wall beside the bar changed by up to " + worst + " levels");
    }

    @Test
    void cleansAPhotoWithoutDarkAreasButReportsNoStripeFigures() {
        PhotoDenoiser.Result result = denoiser.clean(StripedPhotos.bright());

        assertNotNull(result.image());
        assertNull(result.stripeBefore());
        assertNull(result.stripeAfter());
    }

    @Test
    void handlesTinyPhotos() {
        Random random = new Random(7);
        BufferedImage photo = new BufferedImage(5, 3, BufferedImage.TYPE_3BYTE_BGR);
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 5; x++) {
                photo.setRGB(x, y, random.nextInt(0xffffff));
            }
        }

        BufferedImage cleaned = denoiser.clean(photo).image();

        assertEquals(5, cleaned.getWidth());
        assertEquals(3, cleaned.getHeight());
    }

    /**
     * Spread across columns of each column's mean, averaged over the channels.
     * With thinOnly, each column mean is first compared with the average of
     * the column means within 12 of it, which keeps only narrow stripes.
     */
    private static double columnMeanSpread(BufferedImage image, int fromX, int toX,
                                           boolean thinOnly) {
        double total = 0;
        for (int channel = 0; channel < 3; channel++) {
            int n = toX - fromX;
            double[] means = new double[n];
            for (int x = fromX; x < toX; x++) {
                double sum = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    sum += image.getRaster().getSample(x, y, channel);
                }
                means[x - fromX] = sum / image.getHeight();
            }
            if (thinOnly) {
                double[] thin = new double[n];
                for (int x = 0; x < n; x++) {
                    double local = 0;
                    int count = 0;
                    for (int k = Math.max(0, x - 12); k <= Math.min(n - 1, x + 12); k++) {
                        local += means[k];
                        count++;
                    }
                    thin[x] = means[x] - local / count;
                }
                means = thin;
            }
            total += standardDeviation(means);
        }
        return total / 3;
    }

    /** Standard deviation of all pixel values away from the edges, averaged over the channels. */
    private static double pixelSpread(BufferedImage image) {
        int margin = 16;
        double total = 0;
        for (int channel = 0; channel < 3; channel++) {
            int w = image.getWidth() - 2 * margin;
            int h = image.getHeight() - 2 * margin;
            double[] values = new double[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    values[y * w + x] = image.getRaster().getSample(x + margin, y + margin, channel);
                }
            }
            total += standardDeviation(values);
        }
        return total / 3;
    }

    private static double mean(BufferedImage image, int channel) {
        double sum = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                sum += image.getRaster().getSample(x, y, channel);
            }
        }
        return sum / (image.getWidth() * image.getHeight());
    }

    private static double columnMean(BufferedImage image, int x) {
        double sum = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            sum += image.getRaster().getSample(x, y, 0);
        }
        return sum / image.getHeight();
    }

    private static double standardDeviation(double[] values) {
        double mean = 0;
        for (double value : values) mean += value;
        mean /= values.length;
        double variance = 0;
        for (double value : values) variance += (value - mean) * (value - mean);
        return Math.sqrt(variance / values.length);
    }
}
