package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.EventTriggerReceipt;
import com.smartdoorbell.gateway.repository.EventTriggerReceiptRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

@Service
public class EventAlertService {
    private static final Logger logger = LoggerFactory.getLogger(EventAlertService.class);
    static final int MAX_CACHE_ENTRIES = 512;
    static final long CACHE_TTL_NANOS = Duration.ofHours(24).toNanos();
    private static final long MAX_WARMED_AGE_SECONDS = TimeUnit.DAYS.toSeconds(3650);

    private final EventTriggerReceiptRepository receiptRepository;
    private final ChimeService chimeService;
    private final NtfyService ntfyService;
    private final LongSupplier nanoTime;
    private final ConcurrentHashMap<String, FastDispatchEntry> fastDispatched =
            new ConcurrentHashMap<>();
    private final Object pruneLock = new Object();

    @Autowired
    public EventAlertService(EventTriggerReceiptRepository receiptRepository,
                             ChimeService chimeService,
                             NtfyService ntfyService) {
        this(receiptRepository, chimeService, ntfyService, System::nanoTime);
    }

    EventAlertService(EventTriggerReceiptRepository receiptRepository,
                      ChimeService chimeService,
                      NtfyService ntfyService,
                      LongSupplier nanoTime) {
        this.receiptRepository = receiptRepository;
        this.chimeService = chimeService;
        this.ntfyService = ntfyService;
        this.nanoTime = nanoTime;
    }

    @PostConstruct
    void warmCache() {
        List<EventTriggerReceipt> recent =
                receiptRepository.findTop100ByOrderByTriggeredAtDesc();
        if (recent == null) {
            return;
        }
        LocalDateTime nowWall = LocalDateTime.now();
        long nowNanos = nanoTime.getAsLong();
        for (EventTriggerReceipt receipt : recent) {
            if (receipt != null && receipt.getEventId() != null) {
                long seenAtNanos = warmedSeenAtNanos(receipt.getTriggeredAt(), nowWall, nowNanos);
                fastDispatched.putIfAbsent(
                        receipt.getEventId(),
                        new FastDispatchEntry(seenAtNanos, new AtomicBoolean(false)));
            }
        }
        pruneCacheIfNeeded();
    }

    public boolean dispatchFastIfNew(String eventId, String eventType, boolean dispatchAlerts) {
        if (!dispatchAlerts || eventId == null) {
            return false;
        }
        AtomicBoolean claimed = new AtomicBoolean(false);
        fastDispatched.computeIfAbsent(eventId, ignored -> {
            claimed.set(true);
            return new FastDispatchEntry(nanoTime.getAsLong(), new AtomicBoolean(true));
        });
        if (claimed.get()) {
            dispatch(eventType);
            pruneCacheIfNeeded();
            return true;
        }
        return false;
    }

    @Transactional
    public synchronized TriggerOutcome trigger(String eventId, String eventType) {
        return trigger(eventId, eventType, true);
    }

    @Transactional
    public synchronized TriggerOutcome trigger(String eventId, String eventType,
                                               boolean dispatchAlerts) {
        Optional<EventTriggerReceipt> existing = receiptRepository.findById(eventId);
        if (existing.isPresent()) {
            markReceiptPersisted(eventId);
            return new TriggerOutcome(eventId, false, existing.get().getTriggeredAt());
        }

        LocalDateTime triggeredAt = LocalDateTime.now();
        EventTriggerReceipt receipt =
                new EventTriggerReceipt(eventId, eventType, triggeredAt);

        // A stale firmware lifecycle event is persisted with a receipt but
        // can never turn into a trailing chime after the cooldown has elapsed.
        if (!dispatchAlerts) {
            logger.info(
                    "Persisting stale {} trigger without dispatching alerts", eventType);
            receiptRepository.saveAndFlush(receipt);
            markReceiptPersisted(eventId);
            return new TriggerOutcome(eventId, true, triggeredAt);
        }

        boolean shouldDispatch = true;
        FastDispatchEntry claimedEntry = null;
        if (eventId != null) {
            AtomicBoolean insertedByTrigger = new AtomicBoolean(false);
            FastDispatchEntry entry = fastDispatched.computeIfAbsent(eventId, ignored -> {
                insertedByTrigger.set(true);
                return new FastDispatchEntry(nanoTime.getAsLong(), new AtomicBoolean(true));
            });
            if (insertedByTrigger.get()) {
                claimedEntry = entry;
            } else {
                shouldDispatch = false;
            }
        }

        try {
            receiptRepository.saveAndFlush(receipt);
        } catch (RuntimeException | Error e) {
            if (claimedEntry != null) {
                fastDispatched.remove(eventId, claimedEntry);
            }
            throw e;
        }

        if (eventId != null) {
            markReceiptPersisted(eventId);
            if (claimedEntry != null) {
                pruneCacheIfNeeded();
            }
        }
        if (shouldDispatch) {
            dispatch(eventType);
        }
        return new TriggerOutcome(eventId, true, triggeredAt);
    }

    @Transactional
    public synchronized boolean completeUpload(String eventId, String eventType) {
        if (eventId != null) {
            Optional<EventTriggerReceipt> receipt = receiptRepository.findById(eventId);
            if (receipt.isPresent()) {
                receipt.get().markUploaded(LocalDateTime.now());
                receiptRepository.save(receipt.get());
                markReceiptPersisted(eventId);
                return false;
            }
            LocalDateTime now = LocalDateTime.now();
            AtomicBoolean insertedByUpload = new AtomicBoolean(false);
            FastDispatchEntry entry = fastDispatched.computeIfAbsent(eventId, ignored -> {
                insertedByUpload.set(true);
                return new FastDispatchEntry(nanoTime.getAsLong(), new AtomicBoolean(true));
            });
            FastDispatchEntry claimedEntry = insertedByUpload.get() ? entry : null;
            // Upload is a last-resort alert path only for the initial press.
            // A repress must be evaluated at its physical edge; falling back
            // here would manufacture the delayed/queued chime we prohibit.
            boolean dispatchFallback =
                    insertedByUpload.get() && !"DOORBELL_REPRESS".equals(eventType);
            EventTriggerReceipt fallbackReceipt =
                    new EventTriggerReceipt(eventId, eventType, now);
            fallbackReceipt.markUploaded(now);
            try {
                receiptRepository.save(fallbackReceipt);
            } catch (RuntimeException | Error e) {
                if (claimedEntry != null) {
                    fastDispatched.remove(eventId, claimedEntry);
                }
                throw e;
            }
            markReceiptPersisted(eventId);
            if (claimedEntry != null) {
                pruneCacheIfNeeded();
            }
            if (dispatchFallback) {
                dispatch(eventType);
            }
            return dispatchFallback;
        }

        boolean dispatchFallback = !"DOORBELL_REPRESS".equals(eventType);
        if (dispatchFallback) {
            dispatch(eventType);
        }
        return dispatchFallback;
    }

    private void markReceiptPersisted(String eventId) {
        if (eventId == null) {
            return;
        }
        FastDispatchEntry entry = fastDispatched.get(eventId);
        if (entry != null) {
            entry.receiptPending().set(false);
            return;
        }
        FastDispatchEntry existing = fastDispatched.putIfAbsent(
                eventId,
                new FastDispatchEntry(nanoTime.getAsLong(), new AtomicBoolean(false)));
        if (existing != null) {
            existing.receiptPending().set(false);
        } else {
            pruneCacheIfNeeded();
        }
    }

    private static long warmedSeenAtNanos(LocalDateTime triggeredAt,
                                          LocalDateTime nowWall,
                                          long nowNanos) {
        if (triggeredAt == null) {
            return nowNanos - CACHE_TTL_NANOS;
        }
        Duration age = Duration.between(triggeredAt, nowWall);
        if (age.isNegative()) {
            return nowNanos;
        }
        if (age.getSeconds() >= MAX_WARMED_AGE_SECONDS) {
            return nowNanos - TimeUnit.SECONDS.toNanos(MAX_WARMED_AGE_SECONDS);
        }
        return nowNanos - age.toNanos();
    }

    private void pruneCacheIfNeeded() {
        if (fastDispatched.size() <= MAX_CACHE_ENTRIES) {
            return;
        }
        synchronized (pruneLock) {
            if (fastDispatched.size() <= MAX_CACHE_ENTRIES) {
                return;
            }
            final long nowNanos = nanoTime.getAsLong();
            fastDispatched.entrySet().removeIf(entry ->
                    !entry.getValue().receiptPending().get()
                            && (nowNanos - entry.getValue().seenAtNanos()) >= CACHE_TTL_NANOS);
            int toRemove = fastDispatched.size() - MAX_CACHE_ENTRIES;
            if (toRemove <= 0) {
                return;
            }
            List<EvictionCandidate> candidates = fastDispatched.entrySet().stream()
                    .map(entry -> new EvictionCandidate(
                            entry.getKey(),
                            entry.getValue(),
                            entry.getValue().receiptPending().get(),
                            nowNanos - entry.getValue().seenAtNanos()))
                    .sorted(Comparator.comparing(EvictionCandidate::receiptPending)
                            .thenComparing(Comparator.comparingLong(EvictionCandidate::ageNanos)
                                    .reversed()))
                    .limit(toRemove)
                    .toList();
            for (EvictionCandidate candidate : candidates) {
                fastDispatched.remove(candidate.key(), candidate.entry());
            }
        }
    }

    private void dispatch(String eventType) {
        try {
            chimeService.ring(eventType);
        } catch (Exception e) {
            logger.error("Failed to dispatch whole-home chime for {}: {}",
                    eventType, e.getMessage(), e);
        }
        try {
            ntfyService.sendNotification(eventType);
        } catch (Exception e) {
            logger.error("Failed to dispatch ntfy notification for {}: {}",
                    eventType, e.getMessage(), e);
        }
    }

    private record FastDispatchEntry(long seenAtNanos, AtomicBoolean receiptPending) {}

    private record EvictionCandidate(String key, FastDispatchEntry entry,
                                     boolean receiptPending, long ageNanos) {}

    public record TriggerOutcome(String eventId, boolean created,
                                 LocalDateTime triggeredAt) {}
}
