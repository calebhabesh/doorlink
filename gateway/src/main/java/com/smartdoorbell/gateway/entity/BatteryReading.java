package com.smartdoorbell.gateway.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One calibrated +BATT sample reported by the doorbell. Firmware samples once
 * per wake before Wi-Fi, camera, or speaker load, so a reading is stored once
 * per wake (keyed by visitor session) rather than once per request.
 *
 * Readings are kept outside the event retention policy so whole charge cycles
 * remain measurable after their events and media have been deleted.
 */
@Entity
@Table(name = "battery_readings", indexes = {
        @Index(name = "idx_battery_readings_device_time",
                columnList = "deviceId, sampledAt"),
        @Index(name = "idx_battery_readings_device_sample",
                columnList = "deviceId, sampleKey")
})
public class BatteryReading {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 64, nullable = false)
    private String deviceId;

    @Column(nullable = false)
    private LocalDateTime sampledAt;

    @Column(nullable = false)
    private int millivolts;

    @Column(length = 80)
    private String sampleKey;

    @Column(length = 64)
    private String eventType;

    protected BatteryReading() {}

    public BatteryReading(String deviceId, LocalDateTime sampledAt,
                          int millivolts, String sampleKey, String eventType) {
        this.deviceId = deviceId;
        this.sampledAt = sampledAt;
        this.millivolts = millivolts;
        this.sampleKey = sampleKey;
        this.eventType = eventType;
    }

    public Long getId() { return id; }
    public String getDeviceId() { return deviceId; }
    public LocalDateTime getSampledAt() { return sampledAt; }
    public int getMillivolts() { return millivolts; }
    public String getSampleKey() { return sampleKey; }
    public String getEventType() { return eventType; }
}
