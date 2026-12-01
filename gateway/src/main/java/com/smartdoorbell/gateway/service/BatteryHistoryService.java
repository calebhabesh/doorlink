package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.BatteryReading;
import com.smartdoorbell.gateway.entity.DeviceStatus;
import com.smartdoorbell.gateway.repository.BatteryReadingRepository;
import com.smartdoorbell.gateway.repository.DeviceStatusRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps per-wake battery voltage history, splits it into charge cycles, and
 * raises one low-battery notification per cycle.
 *
 * The board has no fuel gauge and does not report charger state, so a charge
 * is inferred when a reading rises well above the previous one. Percentages
 * and rates derived here reuse the coarse open-circuit curve in
 * {@link SystemHealthService#estimateBatteryPercentage(Integer)} and are
 * estimates; the stored millivolt values are the measurement.
 */
@Service
public class BatteryHistoryService {
    private static final Logger logger = LoggerFactory.getLogger(BatteryHistoryService.class);
    static final String PRESS_EVENT_TYPE = "DOORBELL_PRESS";
    static final int MIN_RATE_READINGS = 3;
    static final double MIN_RATE_SPAN_DAYS = 3.0;

    private final BatteryReadingRepository readingRepository;
    private final DeviceStatusRepository deviceStatusRepository;
    private final NtfyService ntfyService;

    @Value("${battery.low-alert-millivolts:3600}")
    private int lowAlertMillivolts = 3600;

    @Value("${battery.charge-jump-millivolts:150}")
    private int chargeJumpMillivolts = 150;

    public BatteryHistoryService(BatteryReadingRepository readingRepository,
                                 DeviceStatusRepository deviceStatusRepository,
                                 NtfyService ntfyService) {
        this.readingRepository = readingRepository;
        this.deviceStatusRepository = deviceStatusRepository;
        this.ntfyService = ntfyService;
    }

    void setLowAlertMillivolts(int lowAlertMillivolts) {
        this.lowAlertMillivolts = lowAlertMillivolts;
    }

    void setChargeJumpMillivolts(int chargeJumpMillivolts) {
        this.chargeJumpMillivolts = chargeJumpMillivolts;
    }

    /**
     * Stores the wake's battery sample once. Runs in its own transaction so a
     * history failure can never roll back the caller's press handling.
     *
     * @return true when a new reading was stored
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean record(String deviceId, String sampleKey, String eventType,
                          int millivolts, LocalDateTime sampledAt) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        if (sampleKey != null &&
                readingRepository.existsByDeviceIdAndSampleKey(deviceId, sampleKey)) {
            return false;
        }
        readingRepository.save(new BatteryReading(deviceId, sampledAt,
                millivolts, sampleKey, eventType));

        List<BatteryReading> readings =
                readingRepository.findByDeviceIdOrderBySampledAtAscIdAsc(deviceId);
        if (crossedLowThresholdThisCycle(readings)) {
            logger.warn("Battery for {} is {} mV, below the {} mV alert threshold",
                    deviceId, millivolts, lowAlertMillivolts);
            ntfyService.sendLowBatteryNotification(millivolts,
                    SystemHealthService.estimateBatteryPercentage(millivolts));
        }
        return true;
    }

    /**
     * Seeds history with the last voltage the gateway already knew about, so
     * the first charge after this feature ships is detected as a charge.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void backfillFromDeviceStatus() {
        try {
            for (DeviceStatus status : deviceStatusRepository.findAll()) {
                if (status.getBatteryMillivolts() == null ||
                        status.getBatteryReportedAt() == null ||
                        readingRepository.existsByDeviceId(status.getDeviceId())) {
                    continue;
                }
                readingRepository.save(new BatteryReading(status.getDeviceId(),
                        status.getBatteryReportedAt(), status.getBatteryMillivolts(),
                        "status:" + status.getLastEventId(),
                        status.getLastEventType()));
                logger.info("Seeded battery history for {} with {} mV from {}",
                        status.getDeviceId(), status.getBatteryMillivolts(),
                        status.getBatteryReportedAt());
            }
        } catch (RuntimeException e) {
            logger.warn("Battery history backfill skipped: {}", e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public BatteryReport report(String deviceId, LocalDateTime now) {
        List<BatteryReading> readings = deviceId == null ? List.of()
                : readingRepository.findByDeviceIdOrderBySampledAtAscIdAsc(deviceId);
        List<List<BatteryReading>> grouped = splitIntoCycles(readings);

        List<CycleSummary> cycles = new ArrayList<>();
        List<ReadingPoint> points = new ArrayList<>();
        for (int i = 0; i < grouped.size(); i++) {
            boolean current = i == grouped.size() - 1;
            cycles.add(summarize(i, grouped.get(i), i > 0, current, now));
            for (BatteryReading reading : grouped.get(i)) {
                points.add(new ReadingPoint(reading.getSampledAt(),
                        reading.getMillivolts(),
                        SystemHealthService.estimateBatteryPercentage(
                                reading.getMillivolts()), i));
            }
        }
        CycleSummary currentCycle = cycles.isEmpty() ? null : cycles.get(cycles.size() - 1);
        return new BatteryReport(deviceId, lowAlertMillivolts, chargeJumpMillivolts,
                points, cycles, currentCycle);
    }

    List<List<BatteryReading>> splitIntoCycles(List<BatteryReading> readings) {
        List<List<BatteryReading>> cycles = new ArrayList<>();
        BatteryReading previous = null;
        for (BatteryReading reading : readings) {
            if (previous == null ||
                    reading.getMillivolts() - previous.getMillivolts() >= chargeJumpMillivolts) {
                cycles.add(new ArrayList<>());
            }
            cycles.get(cycles.size() - 1).add(reading);
            previous = reading;
        }
        return cycles;
    }

    boolean crossedLowThresholdThisCycle(List<BatteryReading> readings) {
        List<List<BatteryReading>> cycles = splitIntoCycles(readings);
        if (cycles.isEmpty()) return false;
        List<BatteryReading> current = cycles.get(cycles.size() - 1);
        BatteryReading latest = current.get(current.size() - 1);
        if (latest.getMillivolts() >= lowAlertMillivolts) return false;
        for (int i = 0; i < current.size() - 1; i++) {
            if (current.get(i).getMillivolts() < lowAlertMillivolts) return false;
        }
        return true;
    }

    private CycleSummary summarize(int index, List<BatteryReading> cycle,
                                   boolean chargeDetected, boolean current,
                                   LocalDateTime now) {
        BatteryReading first = cycle.get(0);
        BatteryReading last = cycle.get(cycle.size() - 1);
        LocalDateTime end = current ? now : last.getSampledAt();
        double daysElapsed = days(first.getSampledAt(), end);
        Integer latestPercent =
                SystemHealthService.estimateBatteryPercentage(last.getMillivolts());
        int presses = (int) cycle.stream()
                .filter(reading -> PRESS_EVENT_TYPE.equals(reading.getEventType()))
                .count();

        Double slope = percentPerDaySlope(cycle);
        Double percentPerWeek = slope == null ? null : round1(-slope * 7.0);
        Double daysRemaining = slope == null || !current || latestPercent == null
                ? null : round1(latestPercent / -slope);

        return new CycleSummary(index, first.getSampledAt(), last.getSampledAt(),
                first.getMillivolts(), last.getMillivolts(), latestPercent,
                cycle.size(), presses, round1(daysElapsed), percentPerWeek,
                daysRemaining, chargeDetected, current);
    }

    /** Least-squares slope of estimated percentage against days, or null. */
    static Double percentPerDaySlope(List<BatteryReading> cycle) {
        if (cycle.size() < MIN_RATE_READINGS) return null;
        LocalDateTime origin = cycle.get(0).getSampledAt();
        double span = days(origin, cycle.get(cycle.size() - 1).getSampledAt());
        if (span < MIN_RATE_SPAN_DAYS) return null;

        double sumX = 0, sumY = 0, sumXX = 0, sumXY = 0;
        for (BatteryReading reading : cycle) {
            double x = days(origin, reading.getSampledAt());
            double y = SystemHealthService.estimateBatteryPercentage(
                    reading.getMillivolts());
            sumX += x;
            sumY += y;
            sumXX += x * x;
            sumXY += x * y;
        }
        int n = cycle.size();
        double denominator = n * sumXX - sumX * sumX;
        if (denominator == 0) return null;
        double slope = (n * sumXY - sumX * sumY) / denominator;
        return slope < 0 ? slope : null;
    }

    private static double days(LocalDateTime from, LocalDateTime to) {
        return Duration.between(from, to).toSeconds() / 86400.0;
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    public record BatteryReport(String deviceId, int lowAlertMillivolts,
                                int chargeJumpMillivolts,
                                List<ReadingPoint> readings,
                                List<CycleSummary> cycles,
                                CycleSummary currentCycle) {}

    public record ReadingPoint(LocalDateTime sampledAt, int millivolts,
                               Integer percentEstimate, int cycle) {}

    /**
     * @param chargeDetected false for the first cycle, whose start is simply
     *                       where history begins rather than an observed charge
     */
    public record CycleSummary(int index, LocalDateTime startedAt,
                               LocalDateTime lastReadingAt,
                               int startMillivolts, int latestMillivolts,
                               Integer latestPercentEstimate,
                               int readings, int presses, double daysElapsed,
                               Double percentPerWeekEstimate,
                               Double projectedDaysRemainingEstimate,
                               boolean chargeDetected, boolean current) {}
}
