package com.smartdoorbell.gateway.service.photo;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ColumnStripeFilterTest {

    private final ColumnStripeFilter filter = new ColumnStripeFilter();

    @Test
    void removesColumnStripesFromDarkAreas() {
        BufferedImage photo = StripedPhotos.darkWithColumnStripes(1);

        ColumnStripeFilter.Result result = filter.clean(photo);

        assertTrue(result.changed());
        assertTrue(result.stripeBefore() > 2, "stripes measured: " + result.stripeBefore());
        assertTrue(result.stripeAfter() < 0.35 * result.stripeBefore(),
                result.stripeBefore() + " -> " + result.stripeAfter());
        double before = columnMeanSpread(photo, 0, StripedPhotos.BRIGHT_FROM_X);
        double after = columnMeanSpread(result.image(), 0, StripedPhotos.BRIGHT_FROM_X);
        assertTrue(after < 0.3 * before, before + " -> " + after);
    }

    @Test
    void leavesBrightAreasExactlyAsTheyWere() {
        BufferedImage photo = StripedPhotos.darkWithColumnStripes(2);

        BufferedImage cleaned = filter.clean(photo).image();

        for (int y = 0; y < StripedPhotos.HEIGHT; y++) {
            for (int x = StripedPhotos.BRIGHT_FROM_X; x < StripedPhotos.WIDTH; x++) {
                assertEquals(photo.getRGB(x, y), cleaned.getRGB(x, y));
            }
        }
    }

    @Test
    void leavesAPhotoWithoutDarkAreasAlone() {
        ColumnStripeFilter.Result result = filter.clean(StripedPhotos.bright());

        assertFalse(result.changed());
        assertNull(result.stripeBefore());
        assertNull(result.stripeAfter());
    }

    /*
     * A thin dark bar in front of a grey wall skews the bar's columns in its
     * own band of rows. The correction must not paint that into the wall.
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

        ColumnStripeFilter.Result result = filter.clean(photo);

        assertNotNull(result.image());
        int worst = 0;
        for (int y = 0; y < 240; y++) {
            for (int x = barFrom - 20; x < barTo + 20; x++) {
                boolean bar = x >= barFrom && x < barTo && y >= 20 && y < 150;
                if (bar) continue;
                int[] was = photo.getRaster().getPixel(x, y, (int[]) null);
                int[] now = result.image().getRaster().getPixel(x, y, (int[]) null);
                for (int channel = 0; channel < 3; channel++) {
                    worst = Math.max(worst, Math.abs(now[channel] - was[channel]));
                }
            }
        }
        assertTrue(worst <= 2, "wall beside the bar changed by up to " + worst + " levels");
    }

    /** Spread across columns of each column's mean, averaged over the channels. */
    private static double columnMeanSpread(BufferedImage image, int fromX, int toX) {
        double total = 0;
        for (int channel = 0; channel < 3; channel++) {
            double[] means = new double[toX - fromX];
            for (int x = fromX; x < toX; x++) {
                double sum = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    sum += image.getRaster().getSample(x, y, channel);
                }
                means[x - fromX] = sum / image.getHeight();
            }
            double mean = 0;
            for (double value : means) mean += value;
            mean /= means.length;
            double variance = 0;
            for (double value : means) variance += (value - mean) * (value - mean);
            total += Math.sqrt(variance / means.length);
        }
        return total / 3;
    }
}
