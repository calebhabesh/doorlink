package com.smartdoorbell.gateway.controller;

import com.smartdoorbell.gateway.service.DeviceMetricsService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system/device-metrics")
public class DeviceMetricsController {
    private final DeviceMetricsService deviceMetricsService;

    public DeviceMetricsController(DeviceMetricsService deviceMetricsService) {
        this.deviceMetricsService = deviceMetricsService;
    }

    @GetMapping
    public ResponseEntity<DeviceMetricsService.DeviceMetrics> getMetrics() {
        return ResponseEntity.ok(deviceMetricsService.metrics());
    }
}
