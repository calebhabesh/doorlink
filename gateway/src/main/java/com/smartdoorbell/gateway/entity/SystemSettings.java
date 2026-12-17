package com.smartdoorbell.gateway.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;

import java.util.List;

@Entity
@Table(name = "system_settings")
public class SystemSettings {
    /** The limits offered in Settings, in decimal gigabytes. */
    public static final List<Integer> STORAGE_LIMITS_GB = List.of(1, 5, 10, 20);

    @Id
    private Long id = 1L; // We only ever have one record for global settings

    /**
     * Visits are kept until their photos and recordings reach this size (see
     * StorageLimitService). The default fills the column in for the row saved
     * before it existed.
     */
    @Column(nullable = false)
    @ColumnDefault("5")
    private Integer storageLimitGb = 5;

    @Column(nullable = false)
    private String cameraQuality = "1080p";

    @Column(nullable = false)
    private Boolean notificationsEnabled = true;

    public SystemSettings() {}

    public SystemSettings(Integer storageLimitGb, String cameraQuality, Boolean notificationsEnabled) {
        setStorageLimitGb(storageLimitGb);
        this.cameraQuality = cameraQuality;
        this.notificationsEnabled = notificationsEnabled;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Integer getStorageLimitGb() { return storageLimitGb; }
    public void setStorageLimitGb(Integer storageLimitGb) {
        if (storageLimitGb == null || !STORAGE_LIMITS_GB.contains(storageLimitGb)) {
            throw new IllegalArgumentException(
                    "The storage limit must be one of " + STORAGE_LIMITS_GB + " GB");
        }
        this.storageLimitGb = storageLimitGb;
    }

    public String getCameraQuality() { return cameraQuality; }
    public void setCameraQuality(String cameraQuality) { this.cameraQuality = cameraQuality; }

    public Boolean getNotificationsEnabled() { return notificationsEnabled; }
    public void setNotificationsEnabled(Boolean notificationsEnabled) { this.notificationsEnabled = notificationsEnabled; }
}
