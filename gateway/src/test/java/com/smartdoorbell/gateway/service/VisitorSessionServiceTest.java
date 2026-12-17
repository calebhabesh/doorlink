package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.VisitorSession;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.repository.VisitorSessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@DataJpaTest
@Import(VisitorSessionService.class)
class VisitorSessionServiceTest {

    @Autowired
    private VisitorSessionService visitorSessionService;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private VisitorSessionRepository sessionRepository;

    @AfterEach
    void removeCommittedRows() {
        eventRepository.deleteAll();
        sessionRepository.deleteAll();
    }

    /*
     * The photo-cleanup thread pushes this update with no request or
     * transaction of its own, so build it the same way here.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void sessionUpdateAfterCleanupCarriesTheCleanedPhoto() {
        LocalDateTime now = LocalDateTime.now();
        VisitorSession session = sessionRepository.save(
                new VisitorSession("0123456789abcdef0123456789abcdef", now));
        Event cleaned = new Event(session.getSessionId() + "-1", now, "DOORBELL_PRESS",
                session.getSessionId() + "-1-image.jpg", null);
        cleaned.assignToSession(session, 1);
        cleaned = eventRepository.save(cleaned);
        Event pending = new Event(session.getSessionId() + "-2", now.plusSeconds(4),
                "DOORBELL_REPRESS", Event.PENDING_IMAGE_KEY, null);
        pending.assignToSession(session, 2);
        eventRepository.save(pending);
        eventRepository.recordPhotoCleanup(cleaned.getId(),
                session.getSessionId() + "-1-image-clean-v2.jpg", 3.1f, 0.4f, 2);

        VisitorSession owner = eventRepository.findSessionByEventId(cleaned.getId())
                .orElseThrow();
        var view = visitorSessionService.view(owner);

        assertEquals(session.getSessionId() + "-1-image-clean-v2.jpg",
                view.presses().get(0).cleanImageKey());
        assertNull(view.presses().get(1).imageKey());
        assertNull(view.presses().get(1).cleanImageKey());
    }

    @Test
    void recentListsOnlyTheNewestVisitsAskedFor() {
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < 3; i++) {
            VisitorSession session = sessionRepository.save(new VisitorSession(
                    String.valueOf(i).repeat(32), now.minusDays(i)));
            Event press = new Event(session.getSessionId() + "-1", now.minusDays(i),
                    "DOORBELL_PRESS", session.getSessionId() + "-1-image.jpg", null);
            press.assignToSession(session, 1);
            eventRepository.save(press);
        }
        // A press from before visits existed, newer than two of them.
        eventRepository.save(new Event(now.minusHours(12), "DOORBELL_PRESS", "legacy.jpg"));

        var recent = visitorSessionService.recent(2);

        assertEquals(2, recent.size());
        assertEquals("0".repeat(32), recent.get(0).sessionId());
        assertEquals("legacy.jpg", recent.get(1).latestImageKey());
    }

    @Test
    void aPhotoStillPendingWhenTheVisitEndsIsReportedAsMissing() {
        LocalDateTime now = LocalDateTime.now();
        VisitorSession open = sessionRepository.save(
                new VisitorSession("11111111111111111111111111111111", now));
        VisitorSession closed = new VisitorSession("22222222222222222222222222222222",
                now.minusMinutes(5));
        closed.close(now.minusMinutes(4));
        closed = sessionRepository.save(closed);
        VisitorSession timedOut = sessionRepository.save(
                new VisitorSession("33333333333333333333333333333333", now.minusMinutes(5)));
        for (VisitorSession session : new VisitorSession[] {open, closed, timedOut}) {
            Event press = new Event(session.getSessionId() + "-1", session.getStartedAt(),
                    "DOORBELL_PRESS", Event.PENDING_IMAGE_KEY, null);
            press.assignToSession(session, 1);
            press.markTriggered();
            eventRepository.save(press);
        }

        assertEquals("PHOTO_PENDING",
                visitorSessionService.view(open).presses().get(0).state());
        assertEquals(VisitorSessionService.NO_PHOTO,
                visitorSessionService.view(closed).presses().get(0).state());
        assertEquals(VisitorSessionService.NO_PHOTO,
                visitorSessionService.view(timedOut).presses().get(0).state());
        assertNull(visitorSessionService.view(closed).presses().get(0).imageKey());
    }
}
