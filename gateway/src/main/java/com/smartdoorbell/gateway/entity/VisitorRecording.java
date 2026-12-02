package com.smartdoorbell.gateway.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "visitor_recordings")
public class VisitorRecording {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 96)
    private String recordingId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "event_id", nullable = false)
    @JsonIgnore
    private Event press;

    @Column(nullable = false)
    private String audioKey;

    @Column(nullable = false)
    private Integer durationMs;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    /*
     * Written only by VisitorRecordingRepository.recordVoiceCleanup, never by
     * saving the entity, so saving a press that still holds an older copy of
     * this recording cannot erase them. The levels are RMS dBFS, before and
     * after cleaning, measured on the same moments (see
     * service.voice.VoiceLevels); speech levels are null when no speech was
     * found.
     */
    @Column(insertable = false, updatable = false)
    private String cleanAudioKey;

    @Column(insertable = false, updatable = false)
    private Integer voiceCleanupVersion;

    @Column(insertable = false, updatable = false)
    private Float noiseBeforeDb;

    @Column(insertable = false, updatable = false)
    private Float noiseAfterDb;

    @Column(insertable = false, updatable = false)
    private Float speechBeforeDb;

    @Column(insertable = false, updatable = false)
    private Float speechAfterDb;

    protected VisitorRecording() {}

    public VisitorRecording(String recordingId, Event press, String audioKey,
                            Integer durationMs, LocalDateTime createdAt) {
        this.recordingId = recordingId;
        this.press = press;
        this.audioKey = audioKey;
        this.durationMs = durationMs;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public String getRecordingId() { return recordingId; }
    public Event getPress() { return press; }
    public String getAudioKey() { return audioKey; }
    public Integer getDurationMs() { return durationMs; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public String getCleanAudioKey() { return cleanAudioKey; }
    public Integer getVoiceCleanupVersion() { return voiceCleanupVersion; }
    public Float getNoiseBeforeDb() { return noiseBeforeDb; }
    public Float getNoiseAfterDb() { return noiseAfterDb; }
    public Float getSpeechBeforeDb() { return speechBeforeDb; }
    public Float getSpeechAfterDb() { return speechAfterDb; }
}
