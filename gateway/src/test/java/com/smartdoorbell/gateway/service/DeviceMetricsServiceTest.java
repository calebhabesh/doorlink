package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.EventTriggerReceipt;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DeviceMetricsServiceTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

    private static EventTriggerReceipt receipt(String id, LocalDateTime triggeredAt,
                                               Long uploadAfterMs) {
        EventTriggerReceipt receipt =
                new EventTriggerReceipt(id, "DOORBELL_PRESS", triggeredAt);
        if (uploadAfterMs != null) {
            receipt.markUploaded(triggeredAt.plusNanos(uploadAfterMs * 1_000_000));
        }
        return receipt;
    }

    @Test
    void countsDeliveredPhotosAndLatencyPercentiles() {
        List<EventTriggerReceipt> receipts = new ArrayList<>();
        long[] latenciesMs = {1000, 2000, 2500, 3000, 12000};
        for (int i = 0; i < latenciesMs.length; i++) {
            receipts.add(receipt("p" + i, NOW.minusDays(i + 1), latenciesMs[i]));
        }
        receipts.add(receipt("missed", NOW.minusDays(9), null));
        // Upload-only fallback: delivered, but it has no trigger-to-upload time.
        receipts.add(receipt("fallback", NOW.minusDays(10), 0L));
        // Still in flight: neither a success nor a failure yet.
        receipts.add(receipt("in-flight", NOW.minusSeconds(20), null));

        DeviceMetricsService.PhotoDelivery delivery =
                DeviceMetricsService.photoDelivery(receipts, 30, NOW);

        assertEquals(30, delivery.windowDays());
        assertEquals(7, delivery.presses());
        assertEquals(6, delivery.photosUploaded());
        assertEquals(2.5, delivery.medianSeconds());
        assertEquals(12.0, delivery.p90Seconds());
    }

    @Test
    void emptyWindowHasNoLatency() {
        DeviceMetricsService.PhotoDelivery delivery =
                DeviceMetricsService.photoDelivery(List.of(), 90, NOW);

        assertEquals(0, delivery.presses());
        assertNull(delivery.medianSeconds());
        assertNull(delivery.p90Seconds());
    }
}
