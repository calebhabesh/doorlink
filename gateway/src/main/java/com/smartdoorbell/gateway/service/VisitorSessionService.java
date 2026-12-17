package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.IntercomMessage;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.entity.VisitorSession;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.repository.IntercomMessageRepository;
import com.smartdoorbell.gateway.repository.VisitorSessionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class VisitorSessionService {
    private static final Pattern NUMBERED_PRESS = Pattern.compile("^(.+)-(\\d+)$");
    static final String NO_PHOTO = "NO_PHOTO";
    private final VisitorSessionRepository sessionRepository;
    private final EventRepository eventRepository;
    private final IntercomMessageRepository intercomRepository;

    @Value("${intercom.session.idle-timeout-seconds:60}")
    private long idleTimeoutSeconds;

    @Value("${intercom.session.max-age-seconds:90}")
    private long maxAgeSeconds;

    public VisitorSessionService(VisitorSessionRepository sessionRepository,
                                 EventRepository eventRepository,
                                 IntercomMessageRepository intercomRepository) {
        this.sessionRepository = sessionRepository;
        this.eventRepository = eventRepository;
        this.intercomRepository = intercomRepository;
    }

    @Transactional(readOnly = true)
    public List<SessionView> recent(int limit) {
        int size = Math.max(1, Math.min(limit, 1000));
        List<SessionView> result = new ArrayList<>();
        for (VisitorSession session : sessionRepository.findAll(PageRequest.of(
                0, size, Sort.by(Sort.Direction.DESC, "startedAt")))) {
            result.add(view(session));
        }
        Map<String, List<Event>> legacyGroups = new LinkedHashMap<>();
        for (Event event : eventRepository.findBySessionIsNullOrderByTimestampDesc()) {
            legacyGroups.computeIfAbsent(legacySessionId(event), ignored -> new ArrayList<>())
                    .add(event);
        }
        for (var entry : legacyGroups.entrySet()) {
            result.add(legacyView(entry.getKey(), entry.getValue()));
        }
        result.sort(Comparator.comparing(SessionView::startedAt).reversed());
        return result.stream().limit(size).toList();
    }

    @Transactional(readOnly = true)
    public SessionView view(VisitorSession session) {
        List<Event> events = eventRepository.findBySessionOrderByPressNumberAsc(session);
        boolean open = session.isOpenAt(LocalDateTime.now(), maxAgeSeconds, idleTimeoutSeconds);
        List<PressView> presses = events.stream().map(event -> pressView(event, open)).toList();
        List<ReplyView> replies = intercomRepository
                .findByEventSessionOrderByCreatedAtAsc(session).stream()
                .map(this::replyView).toList();
        String imageKey = events.stream()
                .sorted(Comparator.comparing(Event::getTimestamp).reversed())
                .map(Event::getImageKey).filter(key -> key != null && !key.isBlank()
                        && !Event.PENDING_IMAGE_KEY.equals(key))
                .findFirst().orElse(null);
        LocalDateTime endsAt = session.endsAt(maxAgeSeconds, idleTimeoutSeconds);
        String status = open ? session.getStatus() : "CLOSED";
        int recordingCount = presses.stream().mapToInt(press -> press.recordings().size()).sum();
        return new SessionView(session.getId(), session.getSessionId(),
                session.getStartedAt(), session.getLastActivityAt(), endsAt,
                session.getClosedAt(), status, imageKey, presses.size(),
                recordingCount, presses, replies);
    }

    private SessionView legacyView(String sessionId, List<Event> events) {
        events.sort(Comparator.comparing(Event::getTimestamp));
        List<PressView> presses = events.stream().map(event -> pressView(event, false)).toList();
        List<ReplyView> replies = events.stream()
                .flatMap(event -> event.getIntercomMessages().stream())
                .sorted(Comparator.comparing(IntercomMessage::getCreatedAt))
                .map(this::replyView).toList();
        Event first = events.getFirst();
        Event last = events.getLast();
        String imageKey = events.reversed().stream().map(Event::getImageKey)
                .filter(key -> key != null && !Event.PENDING_IMAGE_KEY.equals(key))
                .findFirst().orElse(null);
        int recordingCount = presses.stream().mapToInt(press -> press.recordings().size()).sum();
        return new SessionView(null, sessionId, first.getTimestamp(),
                last.getTimestamp(), last.getTimestamp(), last.getTimestamp(),
                "CLOSED", imageKey, presses.size(), recordingCount, presses, replies);
    }

    private static String legacySessionId(Event event) {
        if (event.getEventId() != null) {
            var matcher = NUMBERED_PRESS.matcher(event.getEventId());
            if (matcher.matches()) return matcher.group(1);
        }
        return "legacy-" + event.getId();
    }

    /**
     * A photo is uploaded early in the visit and kept only in the doorbell's
     * memory, which deep sleep clears. A press still waiting for its photo
     * once the visit has ended will never get one, so it reports
     * {@value #NO_PHOTO} rather than {@code PHOTO_PENDING} (the dashboard
     * would otherwise show "Photo on its way" for good).
     */
    private PressView pressView(Event event, boolean sessionOpen) {
        List<RecordingView> recordings = event.getVisitorRecordings().stream()
                .map(this::recordingView).toList();
        if (recordings.isEmpty() && event.getAudioKey() != null) {
            recordings = List.of(new RecordingView(
                    (event.getEventId() == null ? "legacy-" + event.getId() : event.getEventId())
                            + "-visitor",
                    event.getAudioKey(), null, null, event.getTimestamp()));
        }
        Integer recordingDurationMs = recordings.stream().map(RecordingView::durationMs)
                .filter(value -> value != null).max(Integer::compareTo).orElse(null);
        Integer durationMs = event.getPressDurationMs() == null
                ? recordingDurationMs : event.getPressDurationMs();
        String state = event.getLifecycleState();
        if (state == null) state = event.getImageKey() == null ||
                Event.PENDING_IMAGE_KEY.equals(event.getImageKey()) ? "PHOTO_PENDING" : "READY";
        if (!sessionOpen && "PHOTO_PENDING".equals(state)) state = NO_PHOTO;
        String imageKey = Event.PENDING_IMAGE_KEY.equals(event.getImageKey())
                ? null : event.getImageKey();
        return new PressView(event.getId(), event.getEventId(),
                event.getPressNumber() == null ? legacyPressNumber(event)
                        : event.getPressNumber(),
                event.getTimestamp(), durationMs, event.getEventType(),
                state, imageKey, imageKey == null ? null : event.getCleanImageKey(),
                recordings);
    }

    private RecordingView recordingView(VisitorRecording recording) {
        return new RecordingView(recording.getRecordingId(), recording.getAudioKey(),
                recording.getCleanAudioKey(), recording.getDurationMs(),
                recording.getCreatedAt());
    }

    private static int legacyPressNumber(Event event) {
        if (event.getEventId() != null) {
            var matcher = NUMBERED_PRESS.matcher(event.getEventId());
            if (matcher.matches()) {
                try {
                    return Math.max(1, Integer.parseInt(matcher.group(2)));
                } catch (NumberFormatException ignored) {
                    // Treat opaque legacy identifiers as first presses.
                }
            }
        }
        return 1;
    }

    private ReplyView replyView(IntercomMessage reply) {
        return new ReplyView(reply.getMessageId(), reply.getSender(), reply.getAudioKey(),
                reply.getDurationMs(), reply.getCreatedAt(), reply.getDeliveredAt());
    }

    public record SessionView(Long id, String sessionId, LocalDateTime startedAt,
                              LocalDateTime lastActivityAt, LocalDateTime endsAt,
                              LocalDateTime closedAt, String status,
                              String latestImageKey, int pressCount,
                              int recordingCount, List<PressView> presses,
                              List<ReplyView> replies) {}

    public record PressView(Long id, String pressId, int pressNumber,
                            LocalDateTime pressedAt, Integer durationMs,
                            String eventType, String state, String imageKey,
                            String cleanImageKey, List<RecordingView> recordings) {}

    /** cleanAudioKey is the cleaned copy (service.voice), null until it is ready. */
    public record RecordingView(String recordingId, String audioKey, String cleanAudioKey,
                                Integer durationMs, LocalDateTime createdAt) {}

    public record ReplyView(String messageId, String sender, String audioKey,
                            Integer durationMs, LocalDateTime createdAt,
                            LocalDateTime deliveredAt) {}
}
