package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.DeviceStatus;
import com.smartdoorbell.gateway.repository.DeviceStatusRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
public class DeviceTelemetryService {
    private static final Logger logger = LoggerFactory.getLogger(DeviceTelemetryService.class);

    private final DeviceStatusRepository deviceStatusRepository;
    private final BatteryHistoryService batteryHistoryService;

    public DeviceTelemetryService(DeviceStatusRepository deviceStatusRepository,
                                  BatteryHistoryService batteryHistoryService) {
        this.deviceStatusRepository = deviceStatusRepository;
        this.batteryHistoryService = batteryHistoryService;
    }

    /**
     * @param wakeKey identifies the device wake that produced this telemetry
     *                (the visitor session). Firmware samples the battery once
     *                per wake and repeats that sample on every request, so the
     *                history keeps one reading per key.
     */
    @Transactional
    public void record(String deviceId, String firmwareVersion, String eventType,
                       String eventId, String wakeKey, Integer wifiRssiDbm,
                       Integer batteryMillivolts) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        DeviceStatus status = deviceStatusRepository.findById(deviceId)
                .orElseGet(() -> new DeviceStatus(deviceId));
        status.record(now, firmwareVersion, eventType,
                eventId, wifiRssiDbm, batteryMillivolts);
        deviceStatusRepository.save(status);

        if (batteryMillivolts != null) {
            try {
                batteryHistoryService.record(deviceId,
                        wakeKey != null ? wakeKey : eventId, eventType,
                        batteryMillivolts, now);
            } catch (RuntimeException e) {
                logger.warn("Could not store battery reading for {}: {}",
                        deviceId, e.getMessage());
            }
        }
    }

    @Transactional
    public void recordFirmwareCheck(String deviceId, Integer rolledBackVersion) {
        DeviceStatus status = deviceStatusRepository.findById(deviceId)
                .orElseGet(() -> new DeviceStatus(deviceId));
        Integer knownRollback = status.getFirmwareRolledBackVersion();
        status.recordFirmwareCheck(LocalDateTime.now(), rolledBackVersion);
        deviceStatusRepository.save(status);

        // An image that fails its self-test usually cannot report why, so this
        // request from the previous version is the first sign of a rollback.
        Integer rollback = status.getFirmwareRolledBackVersion();
        if (rollback != null && !rollback.equals(knownRollback)) {
            logger.warn("Doorbell {} rolled back firmware {} and will not install it again; "
                    + "publish a higher version", deviceId, rollback);
        }
    }

    @Transactional
    public void recordFirmwareReport(String deviceId, String runningVersion,
                                     Integer offeredVersion, String result,
                                     String detail) {
        DeviceStatus status = deviceStatusRepository.findById(deviceId)
                .orElseGet(() -> new DeviceStatus(deviceId));
        status.recordFirmwareReport(LocalDateTime.now(), runningVersion,
                offeredVersion, result, detail);
        deviceStatusRepository.save(status);
    }
}
