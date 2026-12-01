package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.BatteryReading;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest
class BatteryReadingRepositoryTest {
    @Autowired
    private BatteryReadingRepository repository;

    @Test
    void findsReadingsInTimeOrderAndBySampleKey() {
        LocalDateTime t0 = LocalDateTime.of(2026, 12, 1, 9, 0);
        repository.save(new BatteryReading("door", t0.plusDays(2), 4050, "s3", "DOORBELL_PRESS"));
        repository.save(new BatteryReading("door", t0, 4150, "s1", "DOORBELL_PRESS"));
        repository.save(new BatteryReading("door", t0.plusDays(1), 4100, "s2", "DOORBELL_PRESS"));
        repository.save(new BatteryReading("other", t0, 3900, "s1", "DOORBELL_PRESS"));

        List<BatteryReading> readings =
                repository.findByDeviceIdOrderBySampledAtAscIdAsc("door");

        assertEquals(List.of(4150, 4100, 4050),
                readings.stream().map(BatteryReading::getMillivolts).toList());
        assertTrue(repository.existsByDeviceIdAndSampleKey("door", "s2"));
        assertFalse(repository.existsByDeviceIdAndSampleKey("door", "s9"));
        assertTrue(repository.existsByDeviceId("other"));
        assertFalse(repository.existsByDeviceId("missing"));
    }
}
