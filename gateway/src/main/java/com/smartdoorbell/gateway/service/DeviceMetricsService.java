package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.DeviceStatus;
import com.smartdoorbell.gateway.entity.EventTriggerReceipt;
import com.smartdoorbell.gateway.repository.DeviceStatusRepository;
import com.smartdoorbell.gateway.repository.EventTriggerReceiptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Field metrics for the System Health page: battery history from
 * {@link BatteryHistoryService} and photo delivery from trigger receipts.
 *
 * Trigger receipts are kept when the storage limit deletes a visit, so photo
 * delivery can be measured over longer windows than stored events allow. A
 * press only counts once it reached the gateway; a wake that never connected
 * is invisible here.
 */
@Service
public class DeviceMetricsService {
    static final List<Integer> DELIVERY_WINDOWS_DAYS = List.of(30, 90);
    /** Presses newer than this without an upload are still in flight. */
    static final Duration IN_FLIGHT_GRACE = Duration.ofMinutes(2);

    private final DeviceStatusRepository deviceStatusRepository;
    private final EventTriggerReceiptRepository receiptRepository;
    private final BatteryHistoryService batteryHistoryService;

    public DeviceMetricsService(DeviceStatusRepository deviceStatusRepository,
                                EventTriggerReceiptRepository receiptRepository,
                                BatteryHistoryService batteryHistoryService) {
        this.deviceStatusRepository = deviceStatusRepository;
        this.receiptRepository = receiptRepository;
        this.batteryHistoryService = batteryHistoryService;
    }

    @Transactional(readOnly = true)
    public DeviceMetrics metrics() {
        LocalDateTime now = LocalDateTime.now();
        String deviceId = deviceStatusRepository.findTopByOrderByLastSeenDesc()
                .map(DeviceStatus::getDeviceId)
                .orElse(null);
        List<PhotoDelivery> delivery = new ArrayList<>();
        for (int days : DELIVERY_WINDOWS_DAYS) {
            delivery.add(photoDelivery(receiptRepository
                    .findByEventTypeAndTriggeredAtAfter(
                            BatteryHistoryService.PRESS_EVENT_TYPE,
                            now.minusDays(days)), days, now));
        }
        return new DeviceMetrics(now, batteryHistoryService.report(deviceId, now),
                delivery);
    }

    static PhotoDelivery photoDelivery(List<EventTriggerReceipt> receipts,
                                       int windowDays, LocalDateTime now) {
        int presses = 0;
        int uploaded = 0;
        List<Long> latenciesMs = new ArrayList<>();
        for (EventTriggerReceipt receipt : receipts) {
            LocalDateTime uploadedAt = receipt.getUploadedAt();
            if (uploadedAt == null &&
                    receipt.getTriggeredAt().isAfter(now.minus(IN_FLIGHT_GRACE))) {
                continue;
            }
            presses++;
            if (uploadedAt == null) continue;
            uploaded++;
            // Upload-only fallbacks have no separate trigger time.
            if (uploadedAt.isAfter(receipt.getTriggeredAt())) {
                latenciesMs.add(Duration.between(
                        receipt.getTriggeredAt(), uploadedAt).toMillis());
            }
        }
        latenciesMs.sort(Long::compare);
        return new PhotoDelivery(windowDays, presses, uploaded,
                percentile(latenciesMs, 0.5), percentile(latenciesMs, 0.9));
    }

    /** Nearest-rank percentile in seconds, or null when there is no data. */
    static Double percentile(List<Long> sortedMs, double quantile) {
        if (sortedMs.isEmpty()) return null;
        int rank = (int) Math.ceil(quantile * sortedMs.size());
        long value = sortedMs.get(Math.max(0, Math.min(sortedMs.size() - 1, rank - 1)));
        return Math.round(value / 100.0) / 10.0;
    }

    public record DeviceMetrics(LocalDateTime generatedAt,
                                BatteryHistoryService.BatteryReport battery,
                                List<PhotoDelivery> photoDelivery) {}

    /**
     * @param presses       initial presses that reached the gateway
     * @param photosUploaded presses whose capture upload completed
     */
    public record PhotoDelivery(int windowDays, int presses, int photosUploaded,
                                Double medianSeconds, Double p90Seconds) {}
}
