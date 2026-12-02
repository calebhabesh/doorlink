package com.smartdoorbell.gateway.service.voice;

import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.repository.VisitorRecordingRepository;
import com.smartdoorbell.gateway.service.MinioService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cleans visitor voice messages in the background, one at a time, after they
 * are stored (see {@link VoiceCleaner}). The original is kept; the cleaned
 * copy is stored beside it as "<key>-clean-v<version>.wav" and the dashboard
 * plays it once it is ready.
 *
 * <p>When the gateway starts it cleans any stored recording that has no
 * cleaned copy yet or whose copy came from an older filter version, and
 * deletes the copy it replaces. Each version gets its own key because the
 * media endpoint lets browsers cache a key for 30 days.
 */
@Service
public class VoiceCleanupService {

    private static final Logger logger = LoggerFactory.getLogger(VoiceCleanupService.class);
    static final int FILTER_VERSION = 1;

    private final MinioService minioService;
    private final VisitorRecordingRepository recordingRepository;
    private final ApplicationEventPublisher publisher;
    private final VoiceCleaner cleaner = new VoiceCleaner();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "voice-cleanup");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    public VoiceCleanupService(MinioService minioService,
                               VisitorRecordingRepository recordingRepository,
                               ApplicationEventPublisher publisher) {
        this.minioService = minioService;
        this.recordingRepository = recordingRepository;
        this.publisher = publisher;
    }

    /** Queues a stored visitor recording for cleaning. Returns at once. */
    public void submit(Long recordingId) {
        if (recordingId == null) return;
        worker.execute(() -> {
            try {
                clean(recordingId);
            } catch (Exception | OutOfMemoryError e) {
                logger.warn("Could not clean visitor recording {}: {}", recordingId, e.toString());
            }
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanStoredRecordings() {
        List<Long> waiting = recordingRepository.findIdsAwaitingVoiceCleanup(FILTER_VERSION);
        if (waiting.isEmpty()) return;
        logger.info("Cleaning {} stored visitor recordings in the background", waiting.size());
        waiting.forEach(this::submit);
    }

    void clean(Long recordingId) {
        VisitorRecording recording = recordingRepository.findById(recordingId).orElse(null);
        if (recording == null || isCurrent(recording)) return;
        String key = recording.getAudioKey();

        byte[] original = minioService.readBytes(key);
        if (original == null) {
            logger.warn("Visitor recording {} is missing from storage", key);
            return;
        }
        long started = System.nanoTime();
        VoiceCleaner.Result result = cleaner.cleanWav(original);
        if (result == null) {
            logger.warn("Visitor recording {} is not a 16 kHz mono 16-bit WAV", key);
            return;
        }
        String cleanKey = cleanKeyFor(key);
        minioService.uploadBytes(cleanKey, VoiceCleaner.toWav(result.samples()), "audio/wav");
        recordingRepository.recordVoiceCleanup(recordingId, cleanKey,
                toFloat(result.noiseBeforeDb()), toFloat(result.noiseAfterDb()),
                toFloat(result.speechBeforeDb()), toFloat(result.speechAfterDb()),
                FILTER_VERSION);
        logger.info("Visitor recording {} cleaned in {} ms (noise floor {} -> {} dBFS,"
                        + " speech {} -> {} dBFS, gain {} dB)",
                key, (System.nanoTime() - started) / 1_000_000,
                format(result.noiseBeforeDb()), format(result.noiseAfterDb()),
                format(result.speechBeforeDb()), format(result.speechAfterDb()),
                format(result.gainDb()));
        publisher.publishEvent(new VoiceCleanedEvent(recordingId));

        String replaced = recording.getCleanAudioKey();
        if (replaced != null && !replaced.equals(key) && !replaced.equals(cleanKey)) {
            minioService.deleteFile(replaced);
        }
    }

    private static boolean isCurrent(VisitorRecording recording) {
        Integer version = recording.getVoiceCleanupVersion();
        return recording.getCleanAudioKey() != null && version != null
                && version >= FILTER_VERSION;
    }

    static String cleanKeyFor(String key) {
        int dot = key.lastIndexOf('.');
        return (dot > 0 ? key.substring(0, dot) : key) + "-clean-v" + FILTER_VERSION + ".wav";
    }

    private static Float toFloat(Double value) {
        return value == null ? null : value.floatValue();
    }

    private static String format(Double value) {
        return value == null ? "n/a" : String.format("%.1f", value);
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
