package com.smartdoorbell.gateway.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "events")
public class Event {
    public static final String PENDING_IMAGE_KEY = "__PENDING__";
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, length = 64)
    private String eventId;

    @Column(nullable = false)
    private LocalDateTime timestamp;

    @Column(nullable = false)
    private String eventType;

    @Column(nullable = true)
    private String imageKey;

    @Column(nullable = true)
    private String audioKey;

    /*
     * Written only by EventRepository.recordPhotoCleanup, never by saving the
     * entity, so a request still holding an older copy of this press cannot
     * erase them. cleanImageKey equals imageKey when the photo needed no
     * cleanup; photoCleanupVersion is the filter version that made it (null
     * for the first, stripes-only version).
     */
    @Column(insertable = false, updatable = false)
    private String cleanImageKey;

    @Column(insertable = false, updatable = false)
    private Float stripeBefore;

    @Column(insertable = false, updatable = false)
    private Float stripeAfter;

    @Column(insertable = false, updatable = false)
    private Integer photoCleanupVersion;

    /*
     * Camera settings the photo was taken with, reported by firmware 7 and
     * later (null for older uploads): the profile number from CameraProfile,
     * and the exposure in sensor lines and gain (16 = 1.0x) read from the
     * OV5640 right after the photo's frame.
     */
    private Integer cameraProfile;

    private Integer exposureLines;

    @Column(name = "sensor_gain_x16")
    private Integer sensorGainX16;

    /*
     * Per-stage firmware latency and audio/radio telemetry reported on
     * /api/events/trigger by firmware 8 and later (null for v7 and earlier).
     */
    private Integer bootToAppMs;

    private Integer batteryReadMs;

    private Integer cameraInitMs;

    private Integer cameraCaptureMs;

    private Integer wifiConnectMs;

    private Integer pressToTriggerMs;

    @Column(length = 24)
    private String wifiAuthMode;

    private Integer overlapAttenDb;

    private Integer telemetryFlags;

    /*
     * How the Wi-Fi connection went (firmware 12 and later): the access point
     * used and, if the quick reconnect failed, which one refused it and why.
     */
    @Column(length = 96)
    @JsonIgnore
    private String wifiDetail;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "visitor_session_id")
    @JsonIgnore
    private VisitorSession session;

    private Integer pressNumber;

    private Integer pressDurationMs;

    @Column(length = 24)
    private String lifecycleState;

    @OneToMany(mappedBy = "press", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.EAGER)
    private List<VisitorRecording> visitorRecordings = new ArrayList<>();

    @OneToMany(mappedBy = "event", cascade = CascadeType.ALL, orphanRemoval = true)
    @JsonIgnore
    private List<IntercomMessage> intercomMessages = new ArrayList<>();

    public Event() {}

    public Event(LocalDateTime timestamp, String eventType, String imageKey) {
        this.timestamp = timestamp;
        this.eventType = eventType;
        this.imageKey = imageKey;
    }

    public Event(LocalDateTime timestamp, String eventType, String imageKey, String audioKey) {
        this.timestamp = timestamp;
        this.eventType = eventType;
        this.imageKey = imageKey;
        this.audioKey = audioKey;
    }

    public Event(String eventId, LocalDateTime timestamp, String eventType, String imageKey, String audioKey) {
        this.eventId = eventId;
        this.timestamp = timestamp;
        this.eventType = eventType;
        this.imageKey = imageKey;
        this.audioKey = audioKey;
    }

    public Long getId() { return id; }
    public String getEventId() { return eventId; }
    public LocalDateTime getTimestamp() { return timestamp; }
    public String getEventType() { return eventType; }
    public String getImageKey() { return imageKey; }
    public String getAudioKey() { return audioKey; }
    public String getCleanImageKey() { return cleanImageKey; }
    public Float getStripeBefore() { return stripeBefore; }
    public Float getStripeAfter() { return stripeAfter; }
    public Integer getPhotoCleanupVersion() { return photoCleanupVersion; }
    public Integer getCameraProfile() { return cameraProfile; }
    public Integer getExposureLines() { return exposureLines; }
    public Integer getSensorGainX16() { return sensorGainX16; }
    public Integer getBootToAppMs() { return bootToAppMs; }
    public Integer getBatteryReadMs() { return batteryReadMs; }
    public Integer getCameraInitMs() { return cameraInitMs; }
    public Integer getCameraCaptureMs() { return cameraCaptureMs; }
    public Integer getWifiConnectMs() { return wifiConnectMs; }
    public Integer getPressToTriggerMs() { return pressToTriggerMs; }
    public String getWifiAuthMode() { return wifiAuthMode; }
    public Integer getOverlapAttenDb() { return overlapAttenDb; }
    public Integer getTelemetryFlags() { return telemetryFlags; }
    @JsonIgnore
    public String getWifiDetail() { return wifiDetail; }
    public List<IntercomMessage> getIntercomMessages() { return intercomMessages; }
    public VisitorSession getSession() { return session; }
    public Integer getPressNumber() { return pressNumber; }
    public Integer getPressDurationMs() { return pressDurationMs; }
    public String getLifecycleState() { return lifecycleState; }
    public List<VisitorRecording> getVisitorRecordings() { return visitorRecordings; }

    public void assignToSession(VisitorSession session, Integer pressNumber) {
        this.session = session;
        this.pressNumber = pressNumber;
    }

    public void markTriggered() { this.lifecycleState = "PHOTO_PENDING"; }
    public void setImageKey(String imageKey) { this.imageKey = imageKey; }
    public void setAudioKey(String audioKey) { this.audioKey = audioKey; }
    public void recordCameraSettings(Integer profile, Integer exposureLines,
                                     Integer sensorGainX16) {
        this.cameraProfile = profile;
        this.exposureLines = exposureLines;
        this.sensorGainX16 = sensorGainX16;
    }

    public boolean hasTriggerTelemetry() {
        return bootToAppMs != null || batteryReadMs != null || cameraInitMs != null
                || cameraCaptureMs != null || wifiConnectMs != null
                || pressToTriggerMs != null || wifiAuthMode != null
                || overlapAttenDb != null || telemetryFlags != null
                || wifiDetail != null;
    }

    public void recordTriggerTelemetry(Integer bootToAppMs, Integer batteryReadMs,
                                       Integer cameraInitMs, Integer cameraCaptureMs,
                                       Integer wifiConnectMs, Integer pressToTriggerMs,
                                       String wifiAuthMode, Integer overlapAttenDb,
                                       Integer telemetryFlags, String wifiDetail) {
        this.bootToAppMs = bootToAppMs;
        this.batteryReadMs = batteryReadMs;
        this.cameraInitMs = cameraInitMs;
        this.cameraCaptureMs = cameraCaptureMs;
        this.wifiConnectMs = wifiConnectMs;
        this.pressToTriggerMs = pressToTriggerMs;
        this.wifiAuthMode = wifiAuthMode;
        this.overlapAttenDb = overlapAttenDb;
        this.telemetryFlags = telemetryFlags;
        this.wifiDetail = wifiDetail;
    }
    public void addVisitorRecording(VisitorRecording recording) {
        if (recording != null && visitorRecordings.stream().noneMatch(existing ->
                existing.getRecordingId().equals(recording.getRecordingId()))) {
            visitorRecordings.add(recording);
        }
    }
    public void markReady() { this.lifecycleState = "READY"; }
    public void completePress(Integer durationMs) {
        this.pressDurationMs = durationMs;
        this.lifecycleState = durationMs != null && durationMs < 1000
                ? "SHORT_PRESS" : "AUDIO_UPLOADING";
    }
}
