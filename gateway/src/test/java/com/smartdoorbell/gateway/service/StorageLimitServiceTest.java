package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.IntercomMessage;
import com.smartdoorbell.gateway.entity.SystemSettings;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.entity.VisitorSession;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.repository.IntercomMessageRepository;
import com.smartdoorbell.gateway.repository.SystemSettingsRepository;
import com.smartdoorbell.gateway.repository.VisitorRecordingRepository;
import com.smartdoorbell.gateway.repository.VisitorSessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/*
 * The job runs on the scheduler thread with no transaction of its own, so
 * these tests do too, and commit what they set up.
 */
@DataJpaTest
@Import(StorageLimitService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StorageLimitServiceTest {
    private static final long GB = StorageLimitService.BYTES_PER_GB;

    @Autowired private StorageLimitService service;
    @Autowired private EventRepository eventRepository;
    @Autowired private VisitorSessionRepository sessionRepository;
    @Autowired private VisitorRecordingRepository recordingRepository;
    @Autowired private IntercomMessageRepository messageRepository;
    @Autowired private SystemSettingsRepository settingsRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockBean private MinioService minioService;

    private final Map<String, Long> stored = new HashMap<>();
    private final LocalDateTime now = LocalDateTime.now();

    @BeforeEach
    void storage() {
        when(minioService.fileSizes()).thenAnswer(invocation -> new HashMap<>(stored));
        when(minioService.deleteFile(anyString())).thenAnswer(invocation ->
                stored.remove(invocation.<String>getArgument(0)) != null || true);
        settingsRepository.save(new SystemSettings(1, "1080p", true));
    }

    @AfterEach
    void removeCommittedRows() {
        eventRepository.deleteAll();
        sessionRepository.deleteAll();
        settingsRepository.deleteAll();
    }

    @Test
    void keepsEverythingUnderTheLimit() {
        visit("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", now.minusDays(400), GB / 2);

        service.enforceLimit();

        assertEquals(1, eventRepository.count());
        verify(minioService, never()).deleteFile(anyString());
    }

    @Test
    void deletesTheOldestWholeVisitsUntilTheRestFit() {
        String oldest = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String middle = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        String newest = "cccccccccccccccccccccccccccccccc";
        visitWithMessageAndReply(oldest, now.minusDays(90), 400_000_000L);
        visit(middle, now.minusDays(60), 400_000_000L);
        visit(newest, now.minusDays(1), 400_000_000L);
        assertEquals(1_200_000_000L, service.usedBytes());

        service.enforceLimit();

        assertTrue(sessionRepository.findBySessionId(oldest).isEmpty());
        assertTrue(eventRepository.findByEventId(oldest + "-1").isEmpty());
        assertTrue(eventRepository.findByEventId(oldest + "-2").isEmpty());
        assertEquals(0, recordingRepository.count());
        assertEquals(0, messageRepository.count());
        for (String key : List.of(oldest + "-1-image.jpg", oldest + "-1-image-clean-v2.jpg",
                oldest + "-2-visitor.wav", oldest + "-2-visitor-clean-v3.wav",
                oldest + "-2-reply-1.wav")) {
            verify(minioService).deleteFile(key);
        }
        assertTrue(sessionRepository.findBySessionId(middle).isPresent());
        assertTrue(sessionRepository.findBySessionId(newest).isPresent());
        assertEquals(800_000_000L, service.usedBytes());
    }

    @Test
    void filesNoVisitRefersToDoNotCount() {
        visit("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", now.minusDays(400), GB / 2);
        stored.put("left-over.jpg", 3 * GB);

        service.enforceLimit();

        assertEquals(GB / 2, service.usedBytes());
        assertEquals(1, eventRepository.count());
    }

    @Test
    void aVisitWhoseFilesStorageWillNotDeleteIsKeptForTheNextRun() {
        String oldest = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        visit(oldest, now.minusDays(90), GB);
        visit("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", now.minusDays(1), GB);
        when(minioService.deleteFile(oldest + "-1-image-clean-v2.jpg")).thenReturn(false);

        service.enforceLimit();

        assertTrue(eventRepository.findByEventId(oldest + "-1").isPresent());
        assertEquals(2, eventRepository.count());
    }

    @Test
    void aPressWithoutAVisitIsDeletedOnItsOwn() {
        Event legacy = eventRepository.save(new Event(now.minusDays(500), "DOORBELL_PRESS",
                "legacy-image.jpg"));
        stored.put("legacy-image.jpg", GB / 2);
        visit("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", now.minusDays(1), 900_000_000L);

        service.enforceLimit();

        assertFalse(eventRepository.existsById(legacy.getId()));
        assertEquals(1, eventRepository.count());
    }

    @Test
    void removesSessionsLeftWithoutPresses() {
        sessionRepository.save(new VisitorSession("dddddddddddddddddddddddddddddddd",
                now.minusDays(3)));
        sessionRepository.save(new VisitorSession("eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
                now.minusMinutes(1)));

        service.enforceLimit();

        assertTrue(sessionRepository.findBySessionId("dddddddddddddddddddddddddddddddd").isEmpty());
        assertTrue(sessionRepository.findBySessionId("eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee").isPresent());
    }

    /** One press with a photo and its cleaned copy, which together take `bytes`. */
    private void visit(String sessionId, LocalDateTime at, long bytes) {
        VisitorSession session = sessionRepository.save(new VisitorSession(sessionId, at));
        Event press = new Event(sessionId + "-1", at, "DOORBELL_PRESS",
                sessionId + "-1-image.jpg", null);
        press.assignToSession(session, 1);
        press = eventRepository.saveAndFlush(press);
        eventRepository.recordPhotoCleanup(press.getId(), sessionId + "-1-image-clean-v2.jpg",
                null, null, 2);
        stored.put(sessionId + "-1-image.jpg", bytes / 2);
        stored.put(sessionId + "-1-image-clean-v2.jpg", bytes - bytes / 2);
    }

    /** A photo press, then a press with a voice message, and a reply; `bytes` in all. */
    private void visitWithMessageAndReply(String sessionId, LocalDateTime at, long bytes) {
        visit(sessionId, at, bytes / 2);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            VisitorSession session = sessionRepository.findBySessionId(sessionId).orElseThrow();
            Event press = new Event(sessionId + "-2", at.plusSeconds(5), "DOORBELL_REPRESS",
                    Event.PENDING_IMAGE_KEY, sessionId + "-2-visitor.wav");
            press.assignToSession(session, 2);
            press.addVisitorRecording(new VisitorRecording(sessionId + "-2-visitor", press,
                    sessionId + "-2-visitor.wav", 4000, at.plusSeconds(9)));
            press.getIntercomMessages().add(new IntercomMessage(sessionId.substring(0, 30) + "-reply", press,
                    "HOMEOWNER", sessionId + "-2-reply-1.wav", 2000, at.plusSeconds(20)));
            eventRepository.saveAndFlush(press);
            recordingRepository.recordVoiceCleanup(
                    press.getVisitorRecordings().get(0).getId(),
                    sessionId + "-2-visitor-clean-v3.wav", null, null, null, null, 3);
        });
        long rest = bytes - bytes / 2;
        stored.put(sessionId + "-2-visitor.wav", rest / 3);
        stored.put(sessionId + "-2-visitor-clean-v3.wav", rest / 3);
        stored.put(sessionId + "-2-reply-1.wav", rest - 2 * (rest / 3));
    }
}
