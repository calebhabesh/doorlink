package com.smartdoorbell.gateway.entity;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisitorSessionTest {
    private static final long MAX_AGE = 90;
    private static final long IDLE = 60;
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 1, 18, 3, 33);

    @Test
    void withoutAReportTheEndIsEstimatedFromActivity() {
        VisitorSession session = new VisitorSession("session-1", START);
        assertEquals(START.plusSeconds(60), session.endsAt(MAX_AGE, IDLE));

        session.touch(START.plusSeconds(50));
        assertEquals(START.plusSeconds(90), session.endsAt(MAX_AGE, IDLE));
    }

    @Test
    void theDoorbellsReportReplacesTheEstimate() {
        VisitorSession session = new VisitorSession("session-1", START);
        session.reportDeviceEnd(START, 56_400);

        assertEquals(START.plusNanos(56_400_000_000L), session.endsAt(MAX_AGE, IDLE));
        assertTrue(session.isOpenAt(START.plusSeconds(56), MAX_AGE, IDLE));
        assertFalse(session.isOpenAt(START.plusSeconds(57), MAX_AGE, IDLE));
    }

    @Test
    void aReplyKeepsTheSessionOpenPastTheGatewaysOwnEstimate() {
        VisitorSession session = new VisitorSession("session-1", START);
        // The gateway saw nothing after the start, but the doorbell played a
        // reply at 50 s and said it now listens until 86 s.
        session.reportDeviceEnd(START.plusSeconds(50), 36_000);

        assertTrue(session.isOpenAt(START.plusSeconds(70), MAX_AGE, IDLE));
        assertEquals(START.plusSeconds(86), session.endsAt(MAX_AGE, IDLE));
    }

    @Test
    void aLateReportNeverShortensTheSession() {
        VisitorSession session = new VisitorSession("session-1", START);
        session.reportDeviceEnd(START.plusSeconds(10), 60_000);
        session.reportDeviceEnd(START.plusSeconds(11), 30_000);

        assertEquals(START.plusSeconds(70), session.getDeviceEndsAt());
    }

    @Test
    void aClosedSessionEndedWhenItClosedAndTakesNoReports() {
        VisitorSession session = new VisitorSession("session-1", START);
        session.reportDeviceEnd(START, 60_000);
        session.close(START.plusSeconds(20));

        assertEquals(START.plusSeconds(20), session.endsAt(MAX_AGE, IDLE));
        assertFalse(session.isOpenAt(START.plusSeconds(10), MAX_AGE, IDLE));

        session.reportDeviceEnd(START.plusSeconds(25), 60_000);
        assertEquals(START.plusSeconds(60), session.getDeviceEndsAt());
    }

    @Test
    void emptyReportsAreIgnored() {
        VisitorSession session = new VisitorSession("session-1", START);
        session.reportDeviceEnd(START, 0);
        session.reportDeviceEnd(START, -5);
        assertNull(session.getDeviceEndsAt());
    }
}
