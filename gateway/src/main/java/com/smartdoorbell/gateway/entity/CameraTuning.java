package com.smartdoorbell.gateway.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * The single row that says which camera profile the doorbell is given at the
 * end of each visit: a profile name, or "rotate" to step through the test
 * profiles one visit at a time.
 */
@Entity
@Table(name = "camera_tuning")
public class CameraTuning {
    public static final long ID = 1L;

    @Id
    private Long id = ID;

    @Column(nullable = false, length = 16)
    private String selection;

    @Column(nullable = false)
    private Integer rotationIndex = 0;

    private Integer lastOfferedProfile;
    private LocalDateTime lastOfferedAt;
    private LocalDateTime updatedAt;

    protected CameraTuning() {}

    public CameraTuning(String selection) {
        this.selection = selection;
    }

    public String getSelection() { return selection; }
    public int getRotationIndex() { return rotationIndex == null ? 0 : rotationIndex; }
    public Integer getLastOfferedProfile() { return lastOfferedProfile; }
    public LocalDateTime getLastOfferedAt() { return lastOfferedAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }

    public void select(String selection, LocalDateTime at) {
        this.selection = selection;
        this.rotationIndex = 0;
        this.updatedAt = at;
    }

    public void recordOffer(int profile, int nextRotationIndex, LocalDateTime at) {
        this.lastOfferedProfile = profile;
        this.lastOfferedAt = at;
        this.rotationIndex = nextRotationIndex;
    }
}
