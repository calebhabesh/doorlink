package com.smartdoorbell.gateway.service.photo;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.service.MinioService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cleans visitor photos in the background, one at a time, after they are
 * stored. The original is kept; the cleaned copy is stored beside it as
 * "<key>-clean-v<version>.jpg" and the dashboard swaps it in when it is ready.
 *
 * <p>When the gateway starts it cleans any stored photo that has no cleaned
 * copy yet or whose copy came from an older filter version, and deletes the
 * copy it replaces. Each version gets its own key because the media endpoint
 * lets browsers cache a key for 30 days.
 */
@Service
public class PhotoCleanupService {

    private static final Logger logger = LoggerFactory.getLogger(PhotoCleanupService.class);
    static final float JPEG_QUALITY = 0.9f;
    /** Version 1 removed dark-area stripes; version 2 removes stripes and grain. */
    static final int FILTER_VERSION = 2;

    private final MinioService minioService;
    private final EventRepository eventRepository;
    private final ApplicationEventPublisher publisher;
    private final PhotoDenoiser denoiser = new PhotoDenoiser();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "photo-cleanup");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    public PhotoCleanupService(MinioService minioService, EventRepository eventRepository,
                               ApplicationEventPublisher publisher) {
        this.minioService = minioService;
        this.eventRepository = eventRepository;
        this.publisher = publisher;
    }

    /** Queues a press's photo for cleaning. Returns at once. */
    public void submit(Long eventId) {
        if (eventId == null) return;
        worker.execute(() -> {
            try {
                clean(eventId);
            } catch (Exception | OutOfMemoryError e) {
                logger.warn("Could not clean the photo of event {}: {}", eventId, e.toString());
            }
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanStoredPhotos() {
        List<Long> waiting = eventRepository.findIdsAwaitingPhotoCleanup(
                Event.PENDING_IMAGE_KEY, FILTER_VERSION);
        if (waiting.isEmpty()) return;
        logger.info("Cleaning {} stored photos in the background", waiting.size());
        waiting.forEach(this::submit);
    }

    void clean(Long eventId) throws IOException {
        Event event = eventRepository.findById(eventId).orElse(null);
        if (event == null || isCurrent(event)) return;
        String key = event.getImageKey();
        if (key == null || Event.PENDING_IMAGE_KEY.equals(key)) return;

        byte[] original = minioService.readBytes(key);
        if (original == null) {
            logger.warn("Photo {} for event {} is missing from storage", key, eventId);
            return;
        }
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(original));
        if (decoded == null) {
            logger.warn("Photo {} for event {} is not a readable JPEG", key, eventId);
            return;
        }

        long started = System.nanoTime();
        PhotoDenoiser.Result result = denoiser.clean(decoded);
        String cleanKey = cleanKeyFor(key);
        minioService.uploadBytes(cleanKey, encodeJpeg(result.image()), "image/jpeg");
        eventRepository.recordPhotoCleanup(eventId, cleanKey,
                toFloat(result.stripeBefore()), toFloat(result.stripeAfter()), FILTER_VERSION);
        logger.info("Photo {} cleaned in {} ms (stripe strength {} -> {})",
                key, (System.nanoTime() - started) / 1_000_000,
                format(result.stripeBefore()), format(result.stripeAfter()));
        publisher.publishEvent(new PhotoCleanedEvent(eventId));

        String replaced = event.getCleanImageKey();
        if (replaced != null && !replaced.equals(key) && !replaced.equals(cleanKey)) {
            minioService.deleteFile(replaced);
        }
    }

    private static boolean isCurrent(Event event) {
        Integer version = event.getPhotoCleanupVersion();
        return event.getCleanImageKey() != null && version != null && version >= FILTER_VERSION;
    }

    static String cleanKeyFor(String key) {
        int dot = key.lastIndexOf('.');
        return (dot > 0 ? key.substring(0, dot) : key) + "-clean-v" + FILTER_VERSION + ".jpg";
    }

    private static byte[] encodeJpeg(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream output = ImageIO.createImageOutputStream(bytes)) {
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            parameters.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), parameters);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static Float toFloat(Double value) {
        return value == null ? null : value.floatValue();
    }

    private static String format(Double value) {
        return value == null ? "n/a" : String.format("%.2f", value);
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
