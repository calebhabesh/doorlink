package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.DeviceStatus;
import com.smartdoorbell.gateway.repository.DeviceStatusRepository;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDateTime;

@Service
public class SystemHealthService {
    private final DataSource dataSource;
    private final MinioService minioService;
    private final MqttConnectionMonitor mqttMonitor;
    private final DeviceStatusRepository deviceStatusRepository;
    private final FirmwareReleaseService firmwareReleaseService;

    public SystemHealthService(DataSource dataSource,
                               MinioService minioService,
                               MqttConnectionMonitor mqttMonitor,
                               DeviceStatusRepository deviceStatusRepository,
                               FirmwareReleaseService firmwareReleaseService) {
        this.dataSource = dataSource;
        this.minioService = minioService;
        this.mqttMonitor = mqttMonitor;
        this.deviceStatusRepository = deviceStatusRepository;
        this.firmwareReleaseService = firmwareReleaseService;
    }

    public HealthSnapshot snapshot() {
        ComponentHealth database = checkDatabase();
        ComponentHealth storage = minioService.isAvailable()
                ? new ComponentHealth("UP", "S3 API probe succeeded")
                : new ComponentHealth("DOWN", "S3 API probe failed");
        MqttHealth mqtt = new MqttHealth(mqttMonitor.getStatus(),
                mqttMonitor.getLastChangedAt());
        DeviceHealth device;
        DeviceStatus status = null;
        try {
            status = deviceStatusRepository.findTopByOrderByLastSeenDesc().orElse(null);
            device = status == null ? unknownDevice() : toHealth(status);
        } catch (Exception ignored) {
            // Keep the gateway and other component results observable when
            // PostgreSQL is unavailable.
            device = unknownDevice();
        }

        return new HealthSnapshot(Instant.now(),
                new GatewayHealth("UP",
                        ManagementFactory.getRuntimeMXBean().getUptime() / 1000L),
                database, storage, mqtt, device, firmwareHealth(status));
    }

    private FirmwareHealth firmwareHealth(DeviceStatus status) {
        FirmwareReleaseService.Release release = null;
        try {
            release = firmwareReleaseService.current().orElse(null);
        } catch (Exception ignored) {
            // A broken release directory must not hide the rest of the snapshot.
        }
        return new FirmwareHealth(
                status == null ? null : status.getFirmwareVersion(),
                release == null ? null : release.version(),
                release == null ? null : release.builtAt(),
                release == null ? null : release.commit(),
                status == null ? null : status.getFirmwareCheckedAt(),
                status == null ? null : status.getFirmwareRolledBackVersion(),
                status == null ? null : status.getFirmwareUpdateResult(),
                status == null ? null : status.getFirmwareUpdateDetail(),
                status == null ? null : status.getFirmwareUpdateVersion(),
                status == null ? null : status.getFirmwareUpdateAt());
    }

    private ComponentHealth checkDatabase() {
        try (Connection connection = dataSource.getConnection()) {
            if (connection.isValid(1000)) {
                return new ComponentHealth("UP", "Connection validation succeeded");
            }
            return new ComponentHealth("DOWN", "Connection validation returned false");
        } catch (Exception e) {
            return new ComponentHealth("DOWN", "Connection validation failed");
        }
    }

    private DeviceHealth toHealth(DeviceStatus status) {
        Integer batteryMillivolts = status.getBatteryMillivolts();
        return new DeviceHealth("KNOWN", status.getDeviceId(),
                status.getLastSeen(), status.getFirmwareVersion(),
                status.getLastEventType(), status.getLastEventId(),
                status.getWifiRssiDbm(), batteryMillivolts,
                estimateBatteryPercentage(batteryMillivolts),
                status.getBatteryReportedAt(),
                batteryMillivolts == null ? "NOT_REPORTED" : "REPORTED");
    }

    private DeviceHealth unknownDevice() {
        return new DeviceHealth("UNKNOWN", null, null, null, null, null,
                null, null, null, null, "NOT_REPORTED");
    }

    static Integer estimateBatteryPercentage(Integer millivolts) {
        if (millivolts == null) return null;

        // Coarse 1-cell Li-ion open-circuit curve. Firmware samples before the
        // high-current camera/radio work, but cell chemistry, temperature, and
        // charging still make this an estimate; voltage remains authoritative.
        int[] voltagePoints = {
                3300, 3500, 3600, 3700, 3750, 3800,
                3850, 3900, 3950, 4000, 4100, 4200
        };
        int[] percentagePoints = {
                0, 5, 10, 20, 30, 40,
                50, 60, 70, 80, 90, 100
        };
        if (millivolts <= voltagePoints[0]) return 0;
        if (millivolts >= voltagePoints[voltagePoints.length - 1]) return 100;
        for (int i = 1; i < voltagePoints.length; i++) {
            if (millivolts <= voltagePoints[i]) {
                int voltageSpan = voltagePoints[i] - voltagePoints[i - 1];
                int percentageSpan = percentagePoints[i] - percentagePoints[i - 1];
                int offset = millivolts - voltagePoints[i - 1];
                return percentagePoints[i - 1] +
                        (offset * percentageSpan + voltageSpan / 2) / voltageSpan;
            }
        }
        return 100;
    }

    public record HealthSnapshot(Instant checkedAt, GatewayHealth gateway,
                                 ComponentHealth database,
                                 ComponentHealth storage, MqttHealth mqtt,
                                 DeviceHealth device, FirmwareHealth firmware) {}

    /**
     * Over-the-air update state. runningVersion is what the doorbell last
     * reported; publishedVersion is what this gateway currently offers.
     */
    public record FirmwareHealth(String runningVersion, Integer publishedVersion,
                                 String publishedBuiltAt, String publishedCommit,
                                 LocalDateTime lastCheckAt,
                                 Integer rolledBackVersion,
                                 String lastResult, String lastResultDetail,
                                 Integer lastResultVersion,
                                 LocalDateTime lastResultAt) {}

    public record GatewayHealth(String status, long uptimeSeconds) {}
    public record ComponentHealth(String status, String detail) {}
    public record MqttHealth(String status, Instant lastChangedAt) {}
    public record DeviceHealth(String status, String deviceId,
                               LocalDateTime lastSeen, String firmwareVersion,
                               String lastEventType, String lastEventId,
                               Integer wifiRssiDbm,
                               Integer batteryMillivolts,
                               Integer batteryPercentageEstimate,
                               LocalDateTime batteryReportedAt,
                               String batteryStatus) {}
}
