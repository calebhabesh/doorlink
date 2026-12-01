package com.smartdoorbell.gateway.repository;

import com.smartdoorbell.gateway.entity.BatteryReading;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BatteryReadingRepository extends JpaRepository<BatteryReading, Long> {
    boolean existsByDeviceIdAndSampleKey(String deviceId, String sampleKey);

    boolean existsByDeviceId(String deviceId);

    List<BatteryReading> findByDeviceIdOrderBySampledAtAscIdAsc(String deviceId);
}
