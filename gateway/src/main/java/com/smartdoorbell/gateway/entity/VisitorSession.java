package com.smartdoorbell.gateway.entity;

import jakarta.persistence.*;
import java.time.Duration;
import java.time.LocalDateTime;

@Entity
@Table(name = "visitor_sessions")
public class VisitorSession {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String sessionId;

    @Column(nullable = false)
    private LocalDateTime startedAt;

    @Column(nullable = false)
    private LocalDateTime lastActivityAt;

    private LocalDateTime closedAt;

    /** When the doorbell said the session ends, or null for older firmware. */
    private LocalDateTime deviceEndsAt;

    @Column(nullable = false, length = 16)
    private String status;

    protected VisitorSession() {}

    public VisitorSession(String sessionId, LocalDateTime startedAt) {
        this.sessionId = sessionId;
        this.startedAt = startedAt;
        this.lastActivityAt = startedAt;
        this.status = "ACTIVE";
    }

    public Long getId() { return id; }
    public String getSessionId() { return sessionId; }
    public LocalDateTime getStartedAt() { return startedAt; }
    public LocalDateTime getLastActivityAt() { return lastActivityAt; }
    public LocalDateTime getClosedAt() { return closedAt; }
    public LocalDateTime getDeviceEndsAt() { return deviceEndsAt; }
    public String getStatus() { return status; }

    public void touch(LocalDateTime at) {
        if (at != null && at.isAfter(lastActivityAt)) lastActivityAt = at;
    }

    public void close(LocalDateTime at) {
        touch(at);
        closedAt = at;
        status = "CLOSED";
    }

    /**
     * Records the doorbell's own session end, sent as milliseconds from now.
     * The doorbell decides when it stops listening, so its report replaces
     * the gateway's estimate. That end only ever moves later, so a report
     * that arrives out of order cannot shorten the session.
     */
    public void reportDeviceEnd(LocalDateTime now, long endsInMs) {
        if (closedAt != null || endsInMs <= 0) return;
        LocalDateTime end = now.plus(Duration.ofMillis(endsInMs));
        if (deviceEndsAt == null || end.isAfter(deviceEndsAt)) deviceEndsAt = end;
    }

    /**
     * When the session ends: the doorbell's report, or for firmware that does
     * not report one, the same 60/90-second rule estimated from what the
     * gateway saw. A closed session ended when it was closed.
     */
    public LocalDateTime endsAt(long maxAgeSeconds, long idleTimeoutSeconds) {
        LocalDateTime end = deviceEndsAt != null ? deviceEndsAt
                : earlier(startedAt.plusSeconds(maxAgeSeconds),
                        lastActivityAt.plusSeconds(idleTimeoutSeconds));
        return closedAt != null ? earlier(end, closedAt) : end;
    }

    public boolean isOpenAt(LocalDateTime now, long maxAgeSeconds,
                            long idleTimeoutSeconds) {
        return closedAt == null
                && endsAt(maxAgeSeconds, idleTimeoutSeconds).isAfter(now);
    }

    private static LocalDateTime earlier(LocalDateTime left, LocalDateTime right) {
        return left.isBefore(right) ? left : right;
    }
}
