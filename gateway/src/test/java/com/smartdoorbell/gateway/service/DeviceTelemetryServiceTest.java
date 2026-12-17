package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.DeviceStatus;
import com.smartdoorbell.gateway.repository.DeviceStatusRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class DeviceTelemetryServiceTest {
    private final DeviceStatusRepository repository = mock(DeviceStatusRepository.class);
    private final DeviceTelemetryService service =
            new DeviceTelemetryService(repository, mock(BatteryHistoryService.class));

    @Test
    void aNewRollbackIsLoggedOnce(CapturedOutput output) {
        DeviceStatus status = new DeviceStatus("front-door");
        when(repository.findById("front-door")).thenReturn(Optional.of(status));

        service.recordFirmwareCheck("front-door", 0);
        assertThat(output).doesNotContain("rolled back");

        service.recordFirmwareCheck("front-door", 8);
        service.recordFirmwareCheck("front-door", 8);

        assertThat(output.getOut().split("rolled back firmware 8", -1)).hasSize(2);
        assertThat(status.getFirmwareRolledBackVersion()).isEqualTo(8);
    }
}
