package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.entity.VisitorSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(SpringExtension.class)
@DataJpaTest
public class EventRepositoryTest {

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private VisitorSessionRepository sessionRepository;

    @Autowired
    private VisitorRecordingRepository recordingRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    public void testSaveEvent() {
        Event event = new Event(LocalDateTime.now(), "DOORBELL_PRESS", "doorbell-images/test.jpg");
        Event saved = eventRepository.save(event);
        assertNotNull(saved.getId());
    }

    @Test
    public void testSaveEventWithAudio() {
        Event event = new Event(LocalDateTime.now(), "DOORBELL_PRESS", "images/test.jpg", "audio/test.wav");
        Event saved = eventRepository.save(event);
        assertNotNull(saved.getId());
        assertEquals("audio/test.wav", saved.getAudioKey());
    }

    @Test
    public void testFindEventByStableEventId() {
        String eventId = "0123456789abcdef0123456789abcdef";
        eventRepository.save(new Event(eventId, LocalDateTime.now(),
                "DOORBELL_PRESS", "images/test.jpg", null));

        assertTrue(eventRepository.findByEventId(eventId).isPresent());
    }

    @Test
    public void photoCleanupSurvivesASaveOfAnOlderCopyOfThePress() {
        Event press = eventRepository.saveAndFlush(new Event("cleanup-press-1",
                LocalDateTime.now(), "DOORBELL_PRESS", "cleanup-press-1-image.jpg", null));

        eventRepository.recordPhotoCleanup(press.getId(),
                "cleanup-press-1-image-clean-v2.jpg", 3.2f, 0.5f, 2);
        press.completePress(400);
        eventRepository.saveAndFlush(press);
        entityManager.clear();

        Event reloaded = eventRepository.findById(press.getId()).orElseThrow();
        assertEquals("cleanup-press-1-image-clean-v2.jpg", reloaded.getCleanImageKey());
        assertEquals(3.2f, reloaded.getStripeBefore());
        assertEquals(0.5f, reloaded.getStripeAfter());
        assertEquals(2, reloaded.getPhotoCleanupVersion());
        assertEquals("SHORT_PRESS", reloaded.getLifecycleState());
    }

    @Test
    public void onlyStoredPhotosNotCleanedByTheCurrentFilterAwaitCleanup() {
        LocalDateTime now = LocalDateTime.now();
        Event waiting = eventRepository.save(new Event("cleanup-wait-1", now,
                "DOORBELL_PRESS", "cleanup-wait-1-image.jpg", null));
        eventRepository.save(new Event("cleanup-pending-1", now,
                "DOORBELL_PRESS", Event.PENDING_IMAGE_KEY, null));
        eventRepository.save(new Event("cleanup-audio-1", now,
                "DOORBELL_PRESS", null, "cleanup-audio-1.wav"));
        Event cleaned = eventRepository.saveAndFlush(new Event("cleanup-done-1", now,
                "DOORBELL_PRESS", "cleanup-done-1-image.jpg", null));
        eventRepository.recordPhotoCleanup(cleaned.getId(), "cleanup-done-1-image-clean-v2.jpg",
                null, null, 2);
        Event olderFilter = eventRepository.saveAndFlush(new Event("cleanup-old-1",
                now.minusMinutes(1), "DOORBELL_PRESS", "cleanup-old-1-image.jpg", null));
        eventRepository.recordPhotoCleanup(olderFilter.getId(), "cleanup-old-1-image-clean.jpg",
                2.4f, 0.4f, 1);

        // Rows cleaned before the version column existed have no version.
        Event firstFilter = eventRepository.saveAndFlush(new Event("cleanup-v1-1",
                now.minusMinutes(2), "DOORBELL_PRESS", "cleanup-v1-1-image.jpg", null));
        entityManager.getEntityManager().createNativeQuery(
                        "update events set clean_image_key = 'cleanup-v1-1-image-clean.jpg'"
                                + " where id = :id")
                .setParameter("id", firstFilter.getId())
                .executeUpdate();

        assertEquals(java.util.List.of(waiting.getId(), olderFilter.getId(), firstFilter.getId()),
                eventRepository.findIdsAwaitingPhotoCleanup(Event.PENDING_IMAGE_KEY, 2));
    }

    @Test
    public void voiceCleanupSurvivesASaveOfAnOlderCopyOfThePress() {
        Event press = new Event("voice-press-1", LocalDateTime.now(), "DOORBELL_PRESS",
                Event.PENDING_IMAGE_KEY, null);
        VisitorRecording recording = new VisitorRecording("voice-press-1-visitor", press,
                "voice-press-1-visitor.wav", 4000, LocalDateTime.now());
        press.addVisitorRecording(recording);
        press = eventRepository.saveAndFlush(press);
        Long recordingId = press.getVisitorRecordings().get(0).getId();

        recordingRepository.recordVoiceCleanup(recordingId, "voice-press-1-visitor-clean-v1.wav",
                -51.5f, -56.0f, -25.2f, -20.0f, 1);
        press.completePress(4000);
        eventRepository.saveAndFlush(press);
        entityManager.clear();

        VisitorRecording reloaded = recordingRepository.findById(recordingId).orElseThrow();
        assertEquals("voice-press-1-visitor-clean-v1.wav", reloaded.getCleanAudioKey());
        assertEquals(1, reloaded.getVoiceCleanupVersion());
        assertEquals(-51.5f, reloaded.getNoiseBeforeDb());
        assertEquals(-56.0f, reloaded.getNoiseAfterDb());
        assertEquals(-25.2f, reloaded.getSpeechBeforeDb());
        assertEquals(-20.0f, reloaded.getSpeechAfterDb());
    }

    @Test
    public void onlyRecordingsNotCleanedByTheCurrentFilterAwaitVoiceCleanup() {
        LocalDateTime now = LocalDateTime.now();
        Event press = new Event("voice-wait-1", now, "DOORBELL_PRESS",
                Event.PENDING_IMAGE_KEY, null);
        VisitorRecording waiting = new VisitorRecording("voice-wait-1-visitor", press,
                "voice-wait-1-visitor.wav", 2000, now);
        VisitorRecording cleaned = new VisitorRecording("voice-wait-1-second", press,
                "voice-wait-1-second.wav", 2000, now.minusMinutes(1));
        VisitorRecording olderFilter = new VisitorRecording("voice-wait-1-third", press,
                "voice-wait-1-third.wav", 2000, now.minusMinutes(2));
        press.addVisitorRecording(waiting);
        press.addVisitorRecording(cleaned);
        press.addVisitorRecording(olderFilter);
        eventRepository.saveAndFlush(press);
        recordingRepository.recordVoiceCleanup(cleaned.getId(), "voice-wait-1-second-clean-v2.wav",
                null, null, null, null, 2);
        recordingRepository.recordVoiceCleanup(olderFilter.getId(),
                "voice-wait-1-third-clean-v1.wav", null, null, null, null, 1);

        assertEquals(java.util.List.of(waiting.getId(), olderFilter.getId()),
                recordingRepository.findIdsAwaitingVoiceCleanup(2));
    }

    @Test
    public void testOrderedPressesAndRecordingBelongToOneSession() {
        LocalDateTime startedAt = LocalDateTime.now();
        VisitorSession session = sessionRepository.save(
                new VisitorSession("0123456789abcdef0123456789abcdef", startedAt));
        Event first = new Event(session.getSessionId() + "-1", startedAt,
                "DOORBELL_PRESS", "images/first.jpg", null);
        first.assignToSession(session, 1);
        eventRepository.save(first);
        Event second = new Event(session.getSessionId() + "-2",
                startedAt.plusSeconds(3), "DOORBELL_REPRESS",
                Event.PENDING_IMAGE_KEY, null);
        second.assignToSession(session, 2);
        second = eventRepository.save(second);
        recordingRepository.save(new VisitorRecording(
                second.getEventId() + "-visitor", second, "audio/second.wav",
                2400, startedAt.plusSeconds(5)));

        var presses = eventRepository.findBySessionOrderByPressNumberAsc(session);
        assertEquals(2, presses.size());
        assertEquals(1, presses.get(0).getPressNumber());
        assertEquals(2, presses.get(1).getPressNumber());
        assertTrue(recordingRepository.findByRecordingId(
                second.getEventId() + "-visitor").isPresent());
    }

    @Test
    public void testSaveEventWithTriggerTelemetry() {
        Event press = new Event("telemetry-press-1", LocalDateTime.now(),
                "DOORBELL_PRESS", Event.PENDING_IMAGE_KEY, null);
        press.recordTriggerTelemetry(180, 2, 105, 415, 475, 1020,
                "WPA2_WPA3_PSK", 9, 34, "ap=a1b2,rssi=-58,fails=0");
        Event saved = eventRepository.saveAndFlush(press);
        entityManager.clear();

        Event reloaded = eventRepository.findById(saved.getId()).orElseThrow();
        assertEquals(180, reloaded.getBootToAppMs());
        assertEquals(2, reloaded.getBatteryReadMs());
        assertEquals(105, reloaded.getCameraInitMs());
        assertEquals(415, reloaded.getCameraCaptureMs());
        assertEquals(475, reloaded.getWifiConnectMs());
        assertEquals(1020, reloaded.getPressToTriggerMs());
        assertEquals("WPA2_WPA3_PSK", reloaded.getWifiAuthMode());
        assertEquals(9, reloaded.getOverlapAttenDb());
        assertEquals(34, reloaded.getTelemetryFlags());
        assertEquals("ap=a1b2,rssi=-58,fails=0", reloaded.getWifiDetail());
    }
}
