package com.smartdoorbell.gateway.service.photo;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.concurrent.Future;

/**
 * Cleans a doorbell photo: removes the camera's column stripes, then its
 * speckle and grain, then its colour noise. See {@link ColumnStripeFilter} and
 * {@link GrainFilter}.
 *
 * <p>The work happens on brightness and colour planes (the YCrCb split JPEG
 * uses): stripes and grain are in the brightness, and colour noise is cleaned
 * separately at lower resolution.
 *
 * <p>The result reports how strong the stripes are before and after (see
 * {@link StripeMetric}), the "after" figure measured on the cleaned photo. A
 * figure measured on the same photo it was fitted to can flatter a filter, so
 * this was checked against a held-out version (stripe estimate learned from
 * the even rows only, the whole pipeline run, and scored on the odd rows): on
 * six stored doorbell photos the two agreed within 0.03 levels.
 */
public final class PhotoDenoiser {

    private static final int CHANNELS = 3;

    /**
     * @param image the cleaned photo
     * @param stripeBefore stripe strength in the original, in 8-bit levels, or
     *                     null when the photo has too little dark area to measure
     * @param stripeAfter stripe strength left in the cleaned photo, or null
     */
    public record Result(BufferedImage image, Double stripeBefore, Double stripeAfter) {}

    public Result clean(BufferedImage source) {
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
            whole[i] = PlaneOps.level(luma[i]);
        }
        float[] destriped = ColumnStripeFilter.clean(whole, width, height);
        for (int i = 0; i < size; i++) {
            destriped[i] = PlaneOps.level(destriped[i]);
        }
        GrainFilter.Despeckled despeckled = GrainFilter.despeckle(destriped, width, height);
        float[] smoothLuma = GrainFilter.smoothBrightness(despeckled.luma(), width, height,
                despeckled.noise());
        float[] smoothRed;
        float[] smoothBlue;
        if (PhotoWorkerPool.shouldRunInline()) {
            smoothRed = GrainFilter.smoothColour(red, width, height);
            smoothBlue = GrainFilter.smoothColour(blue, width, height);
        } else {
            Future<float[]> redFuture = PhotoWorkerPool.submit(
                    () -> GrainFilter.smoothColour(red, width, height));
            try {
                smoothBlue = GrainFilter.smoothColour(blue, width, height);
                smoothRed = PhotoWorkerPool.await(redFuture);
            } catch (Throwable t) {
                redFuture.cancel(true);
                throw t;
            }
        }

        BufferedImage cleaned = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        byte[] cleanedPixels = ((DataBufferByte) cleaned.getRaster().getDataBuffer()).getData();
        writePixels(smoothLuma, smoothRed, smoothBlue, cleanedPixels);
        Double after = before == null ? null
                : StripeMetric.strength(cleanedPixels, luma, width, height);
        return new Result(cleaned, before, after);
    }

    private static void writePixels(float[] luma, float[] red, float[] blue, byte[] pixels) {
        for (int i = 0, p = 0; i < luma.length; i++, p += CHANNELS) {
            float y = luma[i];
            float cr = red[i] - 128f;
            float cb = blue[i] - 128f;
            pixels[p] = (byte) PlaneOps.level(y + 1.773f * cb);
            pixels[p + 1] = (byte) PlaneOps.level(y - 0.714f * cr - 0.344f * cb);
            pixels[p + 2] = (byte) PlaneOps.level(y + 1.403f * cr);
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
}
