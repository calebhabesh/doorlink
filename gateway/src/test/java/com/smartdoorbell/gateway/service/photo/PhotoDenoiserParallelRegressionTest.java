package com.smartdoorbell.gateway.service.photo;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.time.Duration;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhotoDenoiserParallelRegressionTest {

    private final PhotoDenoiser denoiser = new PhotoDenoiser();
    private final SingleThreadedPhotoDenoiserReference reference = new SingleThreadedPhotoDenoiserReference();

    @Test
    void matchesSingleThreadedReferenceBitForBitAcrossTestPhotos() {
        assertBitIdentical("darkWithColumnStripes", StripedPhotos.darkWithColumnStripes(1));
        assertBitIdentical("flatWithGrain", StripedPhotos.flatWithGrain(new int[] {120, 90, 60}, 4, 5));
        assertBitIdentical("bright", StripedPhotos.bright());
        assertBitIdentical("nonStripAligned300x101", syntheticStripedPhoto(300, 101, 42));
        assertBitIdentical("tiny5x3", syntheticStripedPhoto(5, 3, 7));
    }

    @Test
    void planeOpsMatchSingleThreadedReferenceBitForBitOnLargePlanes() {
        int width = 321;
        int height = 205;
        Random random = new Random(99);
        float[] plane = new float[width * height];
        for (int i = 0; i < plane.length; i++) {
            plane[i] = random.nextInt(256);
        }

        assertArrayEquals(
                SingleThreadedPhotoDenoiserReference.RefPlaneOps.horizontalMedian(plane, width, height, 12),
                PlaneOps.horizontalMedian(plane, width, height, 12),
                "horizontalMedian must be bit-identical");
        assertArrayEquals(
                SingleThreadedPhotoDenoiserReference.RefPlaneOps.median3x3(plane, width, height),
                PlaneOps.median3x3(plane, width, height),
                "median3x3 must be bit-identical");
        assertArrayEquals(
                SingleThreadedPhotoDenoiserReference.RefPlaneOps.gaussianBlur(plane, width, height, 4, 16),
                PlaneOps.gaussianBlur(plane, width, height, 4, 16),
                "gaussianBlur must be bit-identical");
    }

    @Test
    void poolUsesBoundedDaemonLowPriorityWorkerThreads() {
        int expectedWorkers = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        assertEquals(expectedWorkers, PhotoWorkerPool.WORKERS);
        assertFalse(PhotoWorkerPool.isWorkerThread());

        if (PhotoWorkerPool.WORKERS > 1) {
            boolean ok = PhotoWorkerPool.await(PhotoWorkerPool.submit(() -> {
                Thread current = Thread.currentThread();
                return current.isDaemon()
                        && current.getPriority() == Thread.NORM_PRIORITY - 1
                        && current.getName().startsWith("photo-denoiser-")
                        && PhotoWorkerPool.isWorkerThread();
            }));
            assertTrue(ok);
        }
    }

    @Test
    void nestedPoolSubmissionRunsInlineWithoutDeadlockAndMatchesReference() {
        BufferedImage photo = StripedPhotos.darkWithColumnStripes(11);
        PhotoDenoiser.Result expected = reference.clean(photo);

        if (PhotoWorkerPool.WORKERS <= 1) {
            assertBitIdentical("singleCoreInline", photo);
            return;
        }

        PhotoDenoiser.Result nested = assertTimeoutPreemptively(Duration.ofSeconds(15), () ->
                PhotoWorkerPool.await(PhotoWorkerPool.submit(() -> {
                    assertTrue(PhotoWorkerPool.isWorkerThread());
                    return denoiser.clean(photo);
                })));

        assertArrayEquals(bgrBytes(expected.image()), bgrBytes(nested.image()));
        assertEquals(expected.stripeBefore(), nested.stripeBefore());
        assertEquals(expected.stripeAfter(), nested.stripeAfter());
    }

    @Test
    void matchesReferenceAndMeasuresSpeedupOnFullQxga2048x1536() {
        // Warm up both implementations briefly to reduce cold-JIT distortion.
        BufferedImage warmup = syntheticStripedPhoto(256, 192, 17);
        reference.clean(warmup);
        denoiser.clean(warmup);

        BufferedImage qxga = syntheticStripedPhoto(2048, 1536, 123);

        long refStart = System.nanoTime();
        PhotoDenoiser.Result refResult = reference.clean(qxga);
        long refNanos = System.nanoTime() - refStart;

        long parStart = System.nanoTime();
        PhotoDenoiser.Result parResult = denoiser.clean(qxga);
        long parNanos = System.nanoTime() - parStart;

        assertNotNull(refResult.stripeBefore());
        assertNotNull(refResult.stripeAfter());
        assertEquals(refResult.stripeBefore(), parResult.stripeBefore(),
                "stripeBefore must match single-threaded reference");
        assertEquals(refResult.stripeAfter(), parResult.stripeAfter(),
                "stripeAfter must match single-threaded reference");
        assertArrayEquals(bgrBytes(refResult.image()), bgrBytes(parResult.image()),
                "2048x1536 output must be pixel-for-pixel identical to single-threaded reference");

        double refMs = refNanos / 1_000_000.0;
        double parMs = parNanos / 1_000_000.0;
        double speedup = (double) refNanos / parNanos;
        System.out.printf("PhotoDenoiser 2048x1536: single=%.1f ms, parallel(%d workers)=%.1f ms, speedup=%.2fx%n",
                refMs, PhotoWorkerPool.WORKERS, parMs, speedup);

        if (PhotoWorkerPool.WORKERS >= 2) {
            assertTrue(parNanos < refNanos,
                    String.format("Expected parallel (%d workers, %.1f ms) to beat single-threaded (%.1f ms)",
                            PhotoWorkerPool.WORKERS, parMs, refMs));
        }
    }

    private void assertBitIdentical(String label, BufferedImage photo) {
        PhotoDenoiser.Result refResult = reference.clean(photo);
        PhotoDenoiser.Result parResult = denoiser.clean(photo);

        assertEquals(refResult.stripeBefore(), parResult.stripeBefore(), label + " stripeBefore");
        assertEquals(refResult.stripeAfter(), parResult.stripeAfter(), label + " stripeAfter");
        assertArrayEquals(bgrBytes(refResult.image()), bgrBytes(parResult.image()), label + " pixels");
    }

    private static byte[] bgrBytes(BufferedImage image) {
        return ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
    }

    private static BufferedImage syntheticStripedPhoto(int width, int height, long seed) {
        Random random = new Random(seed);
        int[] columnOffset = new int[width];
        for (int x = 0; x < width; x++) {
            columnOffset[x] = (int) Math.round(random.nextGaussian() * 3.0);
        }
        int brightFromX = (width * 3) / 4;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        byte[] data = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        int idx = 0;
        for (int y = 0; y < height; y++) {
            boolean edgeBand = y > height / 3 && y < (height * 2) / 3;
            for (int x = 0; x < width; x++) {
                int base = x >= brightFromX ? 195 : (edgeBand && x < width / 3 ? 55 : 30);
                int stripe = x >= brightFromX ? 0 : columnOffset[x];
                int grain = (int) Math.round(random.nextGaussian() * 2.5);
                int b = StripedPhotos.clamp(base + stripe + grain - 2);
                int g = StripedPhotos.clamp(base + stripe + grain);
                int r = StripedPhotos.clamp(base + stripe + grain + 3);
                data[idx++] = (byte) b;
                data[idx++] = (byte) g;
                data[idx++] = (byte) r;
            }
        }
        return image;
    }
}
