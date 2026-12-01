package com.smartdoorbell.gateway.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "device_status")
public class DeviceStatus {
    @Id
    @Column(length = 64, nullable = false)
    private String deviceId;

    @Column(nullable = false)
    private LocalDateTime lastSeen;

    private String firmwareVersion;
    private String lastEventType;
    private String lastEventId;
    private Integer wifiRssiDbm;
    private Integer batteryMillivolts;
    private LocalDateTime batteryReportedAt;

    // Over-the-air updates, as last reported by the doorbell.
    private LocalDateTime firmwareCheckedAt;
    private Integer firmwareRolledBackVersion;
    private String firmwareUpdateResult;
    private String firmwareUpdateDetail;
    private Integer firmwareUpdateVersion;
    private LocalDateTime firmwareUpdateAt;

    protected DeviceStatus() {}

    public DeviceStatus(String deviceId) {
        this.deviceId = deviceId;
    }

    public void record(LocalDateTime seenAt, String firmwareVersion,
                       String eventType, String eventId, Integer wifiRssiDbm,
                       Integer batteryMillivolts) {
        this.lastSeen = seenAt;
        this.firmwareVersion = firmwareVersion;
        this.lastEventType = eventType;
        this.lastEventId = eventId;
        this.wifiRssiDbm = wifiRssiDbm;
        if (batteryMillivolts != null) {
            this.batteryMillivolts = batteryMillivolts;
            this.batteryReportedAt = seenAt;
        }
    }

    /** The doorbell asked for the manifest; rolledBackVersion is 0 if none. */
    public void recordFirmwareCheck(LocalDateTime checkedAt, Integer rolledBackVersion) {
        if (lastSeen == null || checkedAt.isAfter(lastSeen)) lastSeen = checkedAt;
        firmwareCheckedAt = checkedAt;
        firmwareRolledBackVersion = rolledBackVersion != null && rolledBackVersion > 0
                ? rolledBackVersion : null;
    }

    public void recordFirmwareReport(LocalDateTime reportedAt, String runningVersion,
                                     Integer offeredVersion, String result,
                                     String detail) {
        if (lastSeen == null || reportedAt.isAfter(lastSeen)) lastSeen = reportedAt;
        firmwareUpdateAt = reportedAt;
        firmwareUpdateResult = result;
        firmwareUpdateDetail = detail == null || detail.isBlank() ? null : detail;
        firmwareUpdateVersion = offeredVersion;
        if ("installed".equals(result)) {
            firmwareVersion = runningVersion;
            firmwareRolledBackVersion = null;
        }
    }

    public String getDeviceId() { return deviceId; }
    public LocalDateTime getLastSeen() { return lastSeen; }
    public String getFirmwareVersion() { return firmwareVersion; }
    public String getLastEventType() { return lastEventType; }
    public String getLastEventId() { return lastEventId; }
    public Integer getWifiRssiDbm() { return wifiRssiDbm; }
    public Integer getBatteryMillivolts() { return batteryMillivolts; }
    public LocalDateTime getBatteryReportedAt() { return batteryReportedAt; }
    public LocalDateTime getFirmwareCheckedAt() { return firmwareCheckedAt; }
    public Integer getFirmwareRolledBackVersion() { return firmwareRolledBackVersion; }
    public String getFirmwareUpdateResult() { return firmwareUpdateResult; }
    public String getFirmwareUpdateDetail() { return firmwareUpdateDetail; }
    public Integer getFirmwareUpdateVersion() { return firmwareUpdateVersion; }
    public LocalDateTime getFirmwareUpdateAt() { return firmwareUpdateAt; }
}
