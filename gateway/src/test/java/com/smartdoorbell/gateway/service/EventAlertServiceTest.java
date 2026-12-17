package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.EventTriggerReceipt;
import com.smartdoorbell.gateway.repository.EventTriggerReceiptRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class EventAlertServiceTest {
    @Mock
    private EventTriggerReceiptRepository receiptRepository;
    @Mock
    private ChimeService chimeService;
    @Mock
    private NtfyService ntfyService;

    private EventAlertService service;

    @BeforeEach
    void setUp() {
        service = new EventAlertService(receiptRepository, chimeService, ntfyService);
    }

    @Test
    void firstTriggerPersistsReceiptBeforeDispatching() {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        EventAlertService.TriggerOutcome outcome =
                service.trigger(eventId, "DOORBELL_PRESS");

        assertTrue(outcome.created());
        verify(receiptRepository).saveAndFlush(any(EventTriggerReceipt.class));
        verify(chimeService).ring("DOORBELL_PRESS");
        verify(ntfyService).sendNotification("DOORBELL_PRESS");
    }

    @Test
    void repeatedTriggerDoesNotDispatchAgain() {
        String eventId = "0123456789abcdef0123456789abcdef";
        EventTriggerReceipt receipt = new EventTriggerReceipt(
                eventId, "DOORBELL_PRESS", LocalDateTime.now());
        when(receiptRepository.findById(eventId)).thenReturn(Optional.of(receipt));

        EventAlertService.TriggerOutcome outcome =
                service.trigger(eventId, "DOORBELL_PRESS");

        assertFalse(outcome.created());
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
    }

    @Test
    void suppressedDelayedTriggerPersistsReceiptWithoutDispatching() {
        String eventId = "0123456789abcdef0123456789abcdef-2";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        EventAlertService.TriggerOutcome outcome =
                service.trigger(eventId, "DOORBELL_REPRESS", false);

        assertTrue(outcome.created());
        verify(receiptRepository).saveAndFlush(any(EventTriggerReceipt.class));
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
    }

    @Test
    void differentPressesInOneSessionEachDispatch() {
        String sessionId = "0123456789abcdef0123456789abcdef";
        String firstPressId = sessionId + "-1";
        String secondPressId = sessionId + "-2";
        when(receiptRepository.findById(firstPressId)).thenReturn(Optional.empty());
        when(receiptRepository.findById(secondPressId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        assertTrue(service.trigger(firstPressId, "DOORBELL_PRESS").created());
        assertTrue(service.trigger(secondPressId, "DOORBELL_REPRESS").created());

        verify(chimeService).ring("DOORBELL_PRESS");
        verify(chimeService).ring("DOORBELL_REPRESS");
        verify(ntfyService).sendNotification("DOORBELL_PRESS");
        verify(ntfyService).sendNotification("DOORBELL_REPRESS");
    }

    @Test
    void uploadWithReceiptSuppressesFallback() {
        String eventId = "0123456789abcdef0123456789abcdef";
        EventTriggerReceipt receipt = new EventTriggerReceipt(
                eventId, "DOORBELL_PRESS", LocalDateTime.now());
        when(receiptRepository.findById(eventId)).thenReturn(Optional.of(receipt));

        assertFalse(service.completeUpload(eventId, "DOORBELL_PRESS"));
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
        verify(receiptRepository).save(receipt);
    }

    @Test
    void uploadWithoutReceiptDispatchesFallback() {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());

        assertTrue(service.completeUpload(eventId, "DOORBELL_PRESS"));
        verify(chimeService).ring("DOORBELL_PRESS");
        verify(ntfyService).sendNotification("DOORBELL_PRESS");
        verify(receiptRepository).save(any(EventTriggerReceipt.class));
    }

    @Test
    void repressUploadWithoutReceiptNeverCreatesDelayedFallbackChime() {
        String eventId = "0123456789abcdef0123456789abcdef-2";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());

        assertFalse(service.completeUpload(eventId, "DOORBELL_REPRESS"));
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
        verify(receiptRepository).save(any(EventTriggerReceipt.class));
    }

    @Test
    void fastDispatchClaimsEventAndSuppressesDuplicateTriggerDispatch() {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        assertTrue(service.dispatchFastIfNew(eventId, "DOORBELL_PRESS", true));
        assertFalse(service.dispatchFastIfNew(eventId, "DOORBELL_PRESS", true));

        EventAlertService.TriggerOutcome outcome =
                service.trigger(eventId, "DOORBELL_PRESS", true);

        assertTrue(outcome.created());
        verify(chimeService, times(1)).ring("DOORBELL_PRESS");
        verify(ntfyService, times(1)).sendNotification("DOORBELL_PRESS");
        verify(receiptRepository).saveAndFlush(any(EventTriggerReceipt.class));
    }

    @Test
    void fastDispatchSuppressesFallbackWhenUploadRacesBeforeTriggerPersists() {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());

        assertTrue(service.dispatchFastIfNew(eventId, "DOORBELL_PRESS", true));
        assertFalse(service.completeUpload(eventId, "DOORBELL_PRESS"));

        verify(chimeService, times(1)).ring("DOORBELL_PRESS");
        verify(ntfyService, times(1)).sendNotification("DOORBELL_PRESS");
        verify(receiptRepository).save(any(EventTriggerReceipt.class));
    }

    @Test
    void fastDispatchSkipsSuppressedAndWarmCacheEntries() {
        String suppressedId = "0123456789abcdef0123456789abcdef-2";
        assertFalse(service.dispatchFastIfNew(suppressedId, "DOORBELL_REPRESS", false));
        assertFalse(service.dispatchFastIfNew(null, "DOORBELL_PRESS", true));

        String warmedId = "fedcba9876543210fedcba9876543210";
        when(receiptRepository.findTop100ByOrderByTriggeredAtDesc()).thenReturn(List.of(
                new EventTriggerReceipt(warmedId, "DOORBELL_PRESS", LocalDateTime.now())));
        service.warmCache();

        assertFalse(service.dispatchFastIfNew(warmedId, "DOORBELL_PRESS", true));
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
    }

    @Test
    void concurrentFastDispatchDispatchesExactlyOnce() throws Exception {
        String eventId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit((Callable<Boolean>) () -> {
                    ready.countDown();
                    assertTrue(go.await(2, TimeUnit.SECONDS));
                    return service.dispatchFastIfNew(eventId, "DOORBELL_PRESS", true);
                }));
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            go.countDown();

            int claimedCount = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(2, TimeUnit.SECONDS)) {
                    claimedCount++;
                }
            }
            assertEquals(1, claimedCount);
            verify(chimeService, times(1)).ring("DOORBELL_PRESS");
            verify(ntfyService, times(1)).sendNotification("DOORBELL_PRESS");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cacheIsBoundedAtMaxEntries() {
        for (int i = 0; i < EventAlertService.MAX_CACHE_ENTRIES + 25; i++) {
            assertTrue(service.dispatchFastIfNew("event-" + i, "DOORBELL_PRESS", true));
        }
        Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(service, "fastDispatched");
        assertTrue(cache.size() <= EventAlertService.MAX_CACHE_ENTRIES,
                "Expected bounded cache size <= " + EventAlertService.MAX_CACHE_ENTRIES
                        + " but was " + cache.size());
    }

    @Test
    void concurrentCachePruningNeverThrowsAndRemainsBounded() throws Exception {
        int threads = 12;
        int perThread = 80;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int threadId = t;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        assertTrue(go.await(2, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    for (int i = 0; i < perThread; i++) {
                        service.dispatchFastIfNew(
                                "burst-" + threadId + "-" + i, "DOORBELL_PRESS", true);
                    }
                }));
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
            Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(service, "fastDispatched");
            assertTrue(cache.size() <= EventAlertService.MAX_CACHE_ENTRIES,
                    "Expected bounded cache size <= " + EventAlertService.MAX_CACHE_ENTRIES
                            + " but was " + cache.size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void chimeFailureDoesNotSkipNtfyOrAbortFastDispatch() {
        String eventId = "chime-failure-event-0001";
        doThrow(new RuntimeException("chime executor down"))
                .when(chimeService).ring("DOORBELL_PRESS");

        assertTrue(service.dispatchFastIfNew(eventId, "DOORBELL_PRESS", true));

        verify(chimeService, times(1)).ring("DOORBELL_PRESS");
        verify(ntfyService, times(1)).sendNotification("DOORBELL_PRESS");
    }

    @Test
    void ntfyRejectionDoesNotAbortFastDispatchOrTriggerPersistence() {
        String eventId = "ntfy-rejected-event-0001";
        doThrow(new TaskRejectedException("async queue full"))
                .when(ntfyService).sendNotification("DOORBELL_PRESS");
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        assertTrue(service.dispatchFastIfNew(eventId, "DOORBELL_PRESS", true));
        EventAlertService.TriggerOutcome outcome =
                service.trigger(eventId, "DOORBELL_PRESS", true);

        assertTrue(outcome.created());
        verify(chimeService, times(1)).ring("DOORBELL_PRESS");
        verify(ntfyService, times(1)).sendNotification("DOORBELL_PRESS");
        verify(receiptRepository, times(1)).saveAndFlush(any(EventTriggerReceipt.class));
    }

    @Test
    void pruningSkipsPendingReceiptsAndEvictsCompletedOldestFirst() {
        AtomicLong fakeNanos = new AtomicLong(1_000_000L);
        EventAlertService timedService = new EventAlertService(
                receiptRepository, chimeService, ntfyService, fakeNanos::get);
        when(receiptRepository.findById(any())).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        // Claim a pending entry without persisting its receipt yet.
        assertTrue(timedService.dispatchFastIfNew("in-flight-pending", "DOORBELL_PRESS", true));

        // Advance monotonic clock past 24h TTL and fill remaining capacity with completed entries.
        fakeNanos.addAndGet(Duration.ofHours(25).toNanos());
        for (int i = 0; i < EventAlertService.MAX_CACHE_ENTRIES; i++) {
            fakeNanos.addAndGet(1_000_000L);
            String id = "completed-" + i;
            assertTrue(timedService.dispatchFastIfNew(id, "DOORBELL_PRESS", true));
            timedService.trigger(id, "DOORBELL_PRESS", true);
        }

        Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(timedService, "fastDispatched");
        assertEquals(EventAlertService.MAX_CACHE_ENTRIES, cache.size());
        assertTrue(cache.containsKey("in-flight-pending"),
                "Pending receipt should not be evicted while completed entries exist");
        assertFalse(cache.containsKey("completed-0"),
                "Oldest completed entry should be evicted first");
        assertTrue(cache.containsKey("completed-" + (EventAlertService.MAX_CACHE_ENTRIES - 1)));
    }

    @Test
    void warmCacheUsesReceiptTriggeredAtOrderingDuringEviction() {
        AtomicLong fakeNanos = new AtomicLong(10_000_000_000L);
        EventAlertService timedService = new EventAlertService(
                receiptRepository, chimeService, ntfyService, fakeNanos::get);
        LocalDateTime now = LocalDateTime.now();
        String olderWarmed = "warmed-older-receipt";
        String newerWarmed = "warmed-newer-receipt";
        when(receiptRepository.findTop100ByOrderByTriggeredAtDesc()).thenReturn(List.of(
                new EventTriggerReceipt(newerWarmed, "DOORBELL_PRESS", now.minusMinutes(5)),
                new EventTriggerReceipt(olderWarmed, "DOORBELL_PRESS", now.minusHours(2))
        ));
        timedService.warmCache();

        when(receiptRepository.findById(any())).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        for (int i = 0; i < EventAlertService.MAX_CACHE_ENTRIES - 1; i++) {
            fakeNanos.addAndGet(1_000_000L);
            String id = "fresh-" + i;
            timedService.dispatchFastIfNew(id, "DOORBELL_PRESS", true);
            timedService.trigger(id, "DOORBELL_PRESS", true);
        }

        Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(timedService, "fastDispatched");
        assertEquals(EventAlertService.MAX_CACHE_ENTRIES, cache.size());
        assertFalse(cache.containsKey(olderWarmed),
                "Older warmed receipt should be evicted before newer warmed receipt");
        assertTrue(cache.containsKey(newerWarmed),
                "Newer warmed receipt should survive eviction of older warmed receipt");
    }

    @Test
    void suppressedTriggerSaveFailureDoesNotPolluteCache() {
        String eventId = "suppressed-db-failure-1";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenThrow(new RuntimeException("db unavailable"));

        assertThrows(RuntimeException.class,
                () -> service.trigger(eventId, "DOORBELL_REPRESS", false));

        Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(service, "fastDispatched");
        assertFalse(cache.containsKey(eventId));
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
    }

    @Test
    void directTriggerSaveFailureRollsBackCacheAndSkipsDispatch() {
        String eventId = "direct-db-failure-1";
        when(receiptRepository.findById(eventId)).thenReturn(Optional.empty());
        when(receiptRepository.saveAndFlush(any()))
                .thenThrow(new RuntimeException("db unavailable"));

        assertThrows(RuntimeException.class,
                () -> service.trigger(eventId, "DOORBELL_PRESS", true));

        Map<?, ?> cache = (Map<?, ?>) ReflectionTestUtils.getField(service, "fastDispatched");
        assertFalse(cache.containsKey(eventId));
        verify(chimeService, never()).ring(any());
        verify(ntfyService, never()).sendNotification(any());
    }
}
