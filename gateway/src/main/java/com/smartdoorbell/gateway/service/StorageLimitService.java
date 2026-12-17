package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.IntercomMessage;
import com.smartdoorbell.gateway.entity.SystemSettings;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.entity.VisitorSession;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.repository.SystemSettingsRepository;
import com.smartdoorbell.gateway.repository.VisitorSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Keeps every visit until the stored photos and recordings reach the limit
 * chosen in Settings, then deletes whole visits, oldest first, until they fit
 * again. This is the only job that deletes visits.
 *
 * <p>Only files that belong to a visit count. A stray file must not push real
 * visits out, because deleting visits would never free its space.
 */
@Service
public class StorageLimitService {

    private static final Logger logger = LoggerFactory.getLogger(StorageLimitService.class);
    static final long BYTES_PER_GB = 1_000_000_000L;

    private final EventRepository eventRepository;
    private final VisitorSessionRepository sessionRepository;
    private final SystemSettingsRepository settingsRepository;
    private final MinioService minioService;
    private final TransactionTemplate transaction;

    public StorageLimitService(EventRepository eventRepository,
                               VisitorSessionRepository sessionRepository,
                               SystemSettingsRepository settingsRepository,
                               MinioService minioService,
                               PlatformTransactionManager transactionManager) {
        this.eventRepository = eventRepository;
        this.sessionRepository = sessionRepository;
        this.settingsRepository = settingsRepository;
        this.minioService = minioService;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** Space taken by the photos and recordings of every stored visit. */
    public long usedBytes() {
        return usedBytes(minioService.fileSizes());
    }

    @Scheduled(cron = "${storage.cleanup.cron:0 0 3 * * *}")
    public void enforceLimit() {
        // A press that failed to save can leave a session with no presses.
        transaction.executeWithoutResult(status -> sessionRepository
                .deleteEmptySessionsStartedBefore(LocalDateTime.now().minusDays(1)));

        int limitGb = settingsRepository.findById(1L).orElseGet(SystemSettings::new)
                .getStorageLimitGb();
        Map<String, Long> fileSizes = minioService.fileSizes();
        long limit = limitGb * BYTES_PER_GB;
        long used = usedBytes(fileSizes);
        if (used <= limit) {
            logger.info("Photos and recordings use {} MB of the {} GB limit; nothing to delete",
                    megabytes(used), limitGb);
            return;
        }

        logger.info("Photos and recordings use {} MB, over the {} GB limit;"
                + " deleting the oldest visits", megabytes(used), limitGb);
        int deleted = 0;
        LocalDateTime newestDeleted = null;
        try {
            while (used > limit) {
                DeletedVisit visit = transaction.execute(status -> deleteOldestVisit(fileSizes));
                if (visit == null) break;
                used -= visit.bytes();
                newestDeleted = visit.startedAt();
                deleted++;
            }
        } catch (RuntimeException e) {
            // The visit keeps its record, so tomorrow's run tries it again.
            logger.error("Storage cleanup stopped early and will try again tomorrow", e);
        }
        logger.info("Deleted {} {}, the newest from {}; photos and recordings now use {} MB",
                deleted, deleted == 1 ? "visit" : "visits", newestDeleted, megabytes(used));
    }

    private long usedBytes(Map<String, Long> fileSizes) {
        return eventRepository.findStoredFileKeys().stream()
                .mapToLong(key -> fileSizes.getOrDefault(key, 0L)).sum();
    }

    /** Deletes the files first: if that fails, the records still say what is left to delete. */
    private DeletedVisit deleteOldestVisit(Map<String, Long> fileSizes) {
        Optional<Event> oldest = eventRepository.findFirstByOrderByTimestampAscIdAsc();
        if (oldest.isEmpty()) return null;
        VisitorSession session = oldest.get().getSession();
        List<Event> presses = session == null ? List.of(oldest.get())
                : eventRepository.findBySessionOrderByPressNumberAsc(session);

        long bytes = 0;
        for (String key : fileKeys(presses)) {
            if (!minioService.deleteFile(key)) {
                throw new IllegalStateException("Could not delete " + key + " from storage");
            }
            Long size = fileSizes.remove(key);
            if (size != null) bytes += size;
        }
        eventRepository.deleteAll(presses);
        if (session != null) {
            eventRepository.flush();
            sessionRepository.delete(session);
        }
        return new DeletedVisit(oldest.get().getTimestamp(), bytes);
    }

    private static Set<String> fileKeys(List<Event> presses) {
        Set<String> keys = new HashSet<>();
        for (Event press : presses) {
            keys.add(press.getImageKey());
            keys.add(press.getCleanImageKey());
            keys.add(press.getAudioKey());
            for (VisitorRecording recording : press.getVisitorRecordings()) {
                keys.add(recording.getAudioKey());
                keys.add(recording.getCleanAudioKey());
            }
            for (IntercomMessage reply : press.getIntercomMessages()) {
                keys.add(reply.getAudioKey());
            }
        }
        keys.removeIf(Objects::isNull);
        keys.remove(Event.PENDING_IMAGE_KEY);
        return keys;
    }

    private static String megabytes(long bytes) {
        return String.format("%.1f", bytes / 1_000_000.0);
    }

    private record DeletedVisit(LocalDateTime startedAt, long bytes) {}
}
