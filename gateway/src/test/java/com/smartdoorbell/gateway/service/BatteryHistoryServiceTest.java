package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.BatteryReading;
import com.smartdoorbell.gateway.entity.DeviceStatus;
import com.smartdoorbell.gateway.repository.BatteryReadingRepository;
import com.smartdoorbell.gateway.repository.DeviceStatusRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BatteryHistoryServiceTest {
    private static final String DEVICE = "front-door";
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 9, 0);

    @Mock
    private BatteryReadingRepository readingRepository;
    @Mock
    private DeviceStatusRepository deviceStatusRepository;
    @Mock
    private NtfyService ntfyService;

    private BatteryHistoryService service;
    private final List<BatteryReading> stored = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new BatteryHistoryService(readingRepository,
                deviceStatusRepository, ntfyService);
        service.setLowAlertMillivolts(3600);
        service.setChargeJumpMillivolts(150);
    }

    private static BatteryReading reading(double days, int millivolts) {
        return reading(days, millivolts, "DOORBELL_PRESS");
    }

    private static BatteryReading reading(double days, int millivolts, String type) {
        return new BatteryReading(DEVICE, T0.plusSeconds((long) (days * 86400)),
                millivolts, "wake-" + days, type);
    }

    private void storeOnSave() {
        when(readingRepository.save(any(BatteryReading.class))).thenAnswer(call -> {
            stored.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(readingRepository.findByDeviceIdOrderBySampledAtAscIdAsc(DEVICE))
                .thenAnswer(call -> List.copyOf(stored));
    }

    @Test
    void repeatedWakeSampleIsStoredOnce() {
        when(readingRepository.existsByDeviceIdAndSampleKey(DEVICE, "session-1"))
                .thenReturn(true);

        assertFalse(service.record(DEVICE, "session-1", "DOORBELL_REPRESS",
                3900, T0));

        verify(readingRepository, never()).save(any());
    }

    @Test
    void lowBatteryAlertFiresOncePerChargeCycle() {
        storeOnSave();

        service.record(DEVICE, "a", "DOORBELL_PRESS", 3700, T0);
        service.record(DEVICE, "b", "DOORBELL_PRESS", 3590, T0.plusDays(1));
        service.record(DEVICE, "c", "DOORBELL_PRESS", 3605, T0.plusDays(2));
        service.record(DEVICE, "d", "DOORBELL_PRESS", 3580, T0.plusDays(3));

        verify(ntfyService).sendLowBatteryNotification(3590, 10);

        // A detected charge starts a new cycle, which may alert again.
        service.record(DEVICE, "e", "DOORBELL_PRESS", 4150, T0.plusDays(4));
        service.record(DEVICE, "f", "DOORBELL_PRESS", 3595, T0.plusDays(60));
        verify(ntfyService).sendLowBatteryNotification(3595, 10);
    }

    @Test
    void noAlertWhileAboveThreshold() {
        storeOnSave();

        service.record(DEVICE, "a", "DOORBELL_PRESS", 3950, T0);
        service.record(DEVICE, "b", "DOORBELL_PRESS", 3600, T0.plusDays(1));

        verify(ntfyService, never()).sendLowBatteryNotification(anyInt(), any());
    }

    @Test
    void reportSplitsCyclesAtChargeJumpAndSummarizesCurrentCycle() {
        when(readingRepository.findByDeviceIdOrderBySampledAtAscIdAsc(DEVICE))
                .thenReturn(List.of(
                        reading(0, 3554, "DOORBELL_REPRESS"),
                        reading(1, 4160),
                        reading(2, 4110),
                        reading(3, 4080, "PIR_MOTION"),
                        reading(5, 4020)));

        BatteryHistoryService.BatteryReport report =
                service.report(DEVICE, T0.plusDays(6));

        assertEquals(2, report.cycles().size());
        BatteryHistoryService.CycleSummary history = report.cycles().get(0);
        assertFalse(history.chargeDetected());
        assertFalse(history.current());
        assertEquals(1, history.readings());

        BatteryHistoryService.CycleSummary current = report.currentCycle();
        assertTrue(current.chargeDetected());
        assertTrue(current.current());
        assertEquals(T0.plusDays(1), current.startedAt());
        assertEquals(4160, current.startMillivolts());
        assertEquals(4020, current.latestMillivolts());
        assertEquals(4, current.readings());
        assertEquals(3, current.presses());
        assertEquals(5.0, current.daysElapsed());
        assertNotNull(current.percentPerWeekEstimate());
        assertTrue(current.percentPerWeekEstimate() > 0);
        assertNotNull(current.projectedDaysRemainingEstimate());

        assertEquals(5, report.readings().size());
        assertEquals(0, report.readings().get(0).cycle());
        assertEquals(1, report.readings().get(4).cycle());
    }

    @Test
    void rateNeedsEnoughReadingsAndSpan() {
        assertNull(BatteryHistoryService.percentPerDaySlope(List.of(
                reading(0, 4150), reading(1, 4100))));
        assertNull(BatteryHistoryService.percentPerDaySlope(List.of(
                reading(0, 4150), reading(1, 4100), reading(2, 4050))));

        Double slope = BatteryHistoryService.percentPerDaySlope(List.of(
                reading(0, 4100), reading(7, 4000), reading(14, 3950)));
        assertNotNull(slope);
        assertEquals(-10.0 / 7.0, slope, 1e-9);
    }

    @Test
    void reportWithoutHistoryHasNoCurrentCycle() {
        BatteryHistoryService.BatteryReport report = service.report(null, T0);

        assertTrue(report.readings().isEmpty());
        assertNull(report.currentCycle());
    }

    @Test
    void backfillSeedsLastKnownVoltageOnlyWithoutHistory() {
        DeviceStatus status = new DeviceStatus(DEVICE);
        status.record(T0, "fw", "DOORBELL_REPRESS", "session-8", -61, 3554);
        when(deviceStatusRepository.findAll()).thenReturn(List.of(status));
        when(readingRepository.existsByDeviceId(DEVICE)).thenReturn(false, true);

        service.backfillFromDeviceStatus();
        service.backfillFromDeviceStatus();

        ArgumentCaptor<BatteryReading> saved = ArgumentCaptor.forClass(BatteryReading.class);
        verify(readingRepository).save(saved.capture());
        assertEquals(3554, saved.getValue().getMillivolts());
        assertEquals(T0, saved.getValue().getSampledAt());
    }
}
