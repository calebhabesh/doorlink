package com.smartdoorbell.gateway.service.camera;

import com.smartdoorbell.gateway.entity.CameraTuning;
import com.smartdoorbell.gateway.repository.CameraTuningRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Chooses the camera profile the doorbell uses for its next visit. The doorbell
 * asks at the end of each visit (its first photo is taken before Wi-Fi is up),
 * stores the answer, and reports with each photo which profile it used.
 */
@Service
public class CameraTuningService {
    public static final String ROTATE = "rotate";

    private final CameraTuningRepository repository;

    public CameraTuningService(CameraTuningRepository repository) {
        this.repository = repository;
    }

    public record Status(String selection, Integer lastOfferedProfile,
                         LocalDateTime lastOfferedAt, LocalDateTime updatedAt,
                         List<CameraProfile> profiles) {}

    /**
     * The profile to hand the doorbell now. With "rotate" each call advances to
     * the next test profile, so one call should mean one visit.
     */
    @Transactional
    public synchronized CameraProfile offerForNextVisit() {
        CameraTuning tuning = load();
        CameraProfile profile;
        int nextIndex = tuning.getRotationIndex();
        if (ROTATE.equals(tuning.getSelection())) {
            int index = Math.floorMod(nextIndex, CameraProfile.ROTATION.size());
            profile = CameraProfile.ROTATION.get(index);
            nextIndex = (index + 1) % CameraProfile.ROTATION.size();
        } else {
            profile = CameraProfile.byName(tuning.getSelection())
                    .orElse(CameraProfile.BASELINE);
        }
        tuning.recordOffer(profile.number(), nextIndex, LocalDateTime.now());
        repository.save(tuning);
        return profile;
    }

    @Transactional(readOnly = true)
    public Status status() {
        return status(load());
    }

    /** Accepts a profile name or "rotate"; anything else is empty. */
    @Transactional
    public synchronized Optional<Status> select(String selection) {
        if (selection == null || !(ROTATE.equals(selection)
                || CameraProfile.byName(selection).isPresent())) {
            return Optional.empty();
        }
        CameraTuning tuning = load();
        tuning.select(selection, LocalDateTime.now());
        return Optional.of(status(repository.save(tuning)));
    }

    private CameraTuning load() {
        return repository.findById(CameraTuning.ID)
                .orElseGet(() -> new CameraTuning(CameraProfile.BASELINE.name()));
    }

    private static Status status(CameraTuning tuning) {
        return new Status(tuning.getSelection(), tuning.getLastOfferedProfile(),
                tuning.getLastOfferedAt(), tuning.getUpdatedAt(), CameraProfile.ALL);
    }
}
