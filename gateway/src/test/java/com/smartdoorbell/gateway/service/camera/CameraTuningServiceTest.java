package com.smartdoorbell.gateway.service.camera;

import com.smartdoorbell.gateway.entity.CameraTuning;
import com.smartdoorbell.gateway.repository.CameraTuningRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CameraTuningServiceTest {
    private final CameraTuningRepository repository = mock(CameraTuningRepository.class);
    private final CameraTuningService service = new CameraTuningService(repository);
    private CameraTuning stored;

    @BeforeEach
    void storeInMemory() {
        stored = null;
        when(repository.findById(CameraTuning.ID))
                .thenAnswer(invocation -> Optional.ofNullable(stored));
        when(repository.save(any(CameraTuning.class))).thenAnswer(invocation -> {
            stored = invocation.getArgument(0);
            return stored;
        });
    }

    @Test
    void offersTheBaselineUntilSomethingIsChosen() {
        assertEquals(0, service.offerForNextVisit().number());
        assertEquals(0, service.offerForNextVisit().number());
        assertEquals("baseline", service.status().selection());
        assertEquals(0, service.status().lastOfferedProfile());
    }

    @Test
    void aNamedProfileIsOfferedEveryVisit() {
        assertTrue(service.select("sharp").isPresent());

        assertEquals(3, service.offerForNextVisit().number());
        assertEquals(3, service.offerForNextVisit().number());
    }

    @Test
    void rotateStepsThroughTheTestProfilesOnePerVisit() {
        service.select("rotate");

        List<Integer> offered = new ArrayList<>();
        for (int visit = 0; visit < 6; visit++) {
            offered.add(service.offerForNextVisit().number());
        }

        assertEquals(List.of(1, 2, 3, 4, 1, 2), offered);
    }

    @Test
    void choosingAgainRestartsTheRotation() {
        service.select("rotate");
        service.offerForNextVisit();
        service.offerForNextVisit();

        service.select("rotate");

        assertEquals(1, service.offerForNextVisit().number());
    }

    @Test
    void unknownSelectionsChangeNothing() {
        service.select("fast");

        assertTrue(service.select("blurry").isEmpty());
        assertTrue(service.select(null).isEmpty());
        assertEquals("fast", service.status().selection());
    }

    @Test
    void everyProfileIsOneTheFirmwareAccepts() {
        // Mirrors camera_tuning_valid() in main/camera_tuning_logic.hpp.
        for (CameraProfile profile : CameraProfile.ALL) {
            assertTrue(profile.gainCeilingX16() >= 0x10 && profile.gainCeilingX16() <= 0x100,
                    profile.name());
            assertTrue(profile.maxExposureLines() == 0
                    || (profile.maxExposureLines() >= 73 && profile.maxExposureLines() <= 1964),
                    profile.name());
            assertTrue(profile.jpegQuality() >= 6 && profile.jpegQuality() <= 20, profile.name());
            assertTrue(profile.frameSizeMode() == 0 || profile.frameSizeMode() == 1,
                    profile.name());
        }
    }

    @Test
    void xgaFastCanBeSelectedExplicitlyAndIsExcludedFromRotation() {
        assertEquals(List.of(1, 2, 3, 4),
                CameraProfile.ROTATION.stream().map(CameraProfile::number).toList());
        assertTrue(service.select("xga-fast").isPresent());

        CameraProfile offered = service.offerForNextVisit();
        assertEquals(5, offered.number());
        assertEquals("xga-fast", offered.name());
        assertEquals(1, offered.frameSizeMode());
    }

    @Test
    void balancedSmallDiffersFromBalancedOnlyInCompression() {
        assertTrue(service.select("balanced-small").isPresent());

        CameraProfile balanced = CameraProfile.byName("balanced").orElseThrow();
        assertEquals(new CameraProfile(6, "balanced-small", balanced.gainCeilingX16(),
                        balanced.maxExposureLines(), CameraProfile.BASELINE.jpegQuality(),
                        balanced.frameSizeMode()),
                service.offerForNextVisit());
    }
}
