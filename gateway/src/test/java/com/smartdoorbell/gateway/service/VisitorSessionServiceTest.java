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
}
