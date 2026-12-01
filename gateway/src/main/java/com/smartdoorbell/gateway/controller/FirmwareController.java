package com.smartdoorbell.gateway.controller;

import com.smartdoorbell.gateway.service.DeviceTelemetryService;
import com.smartdoorbell.gateway.service.FirmwareReleaseService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Over-the-air update endpoints called by the doorbell with its X-API-Key.
 * The doorbell asks for the manifest at the end of each visitor session,
 * downloads the image only if it is newer, and verifies its signature itself.
 */
@RestController
@RequestMapping("/api/firmware")
public class FirmwareController {
    private static final Logger logger = LoggerFactory.getLogger(FirmwareController.class);
    private static final Set<String> RESULTS = Set.of("installed", "failed", "rolled_back");
    private static final Pattern DEVICE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern DETAIL = Pattern.compile("[a-z0-9_]{0,64}");
    private static final Pattern RUNNING_VERSION = Pattern.compile("[\\x21-\\x7e]{1,31}");

    private final FirmwareReleaseService releases;
    private final DeviceTelemetryService telemetry;

    public FirmwareController(FirmwareReleaseService releases,
                              DeviceTelemetryService telemetry) {
        this.releases = releases;
        this.telemetry = telemetry;
    }

    @GetMapping("/manifest")
    public ResponseEntity<Map<String, Object>> manifest(
            @RequestParam(value = "deviceId", required = false) String deviceId,
            @RequestParam(value = "running", required = false) Integer running,
            @RequestParam(value = "rolledBack", required = false) Integer rolledBack) {
        if (deviceId != null && DEVICE_ID.matcher(deviceId).matches()) {
            telemetry.recordFirmwareCheck(deviceId, rolledBack);
        }
        return releases.current()
                .map(release -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("version", release.version());
                    body.put("size", release.size());
                    body.put("url", "/api/firmware/images/" + release.version());
                    return ResponseEntity.ok(body);
                })
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/images/{version}")
    public ResponseEntity<Resource> image(@PathVariable("version") int version) {
        return releases.current()
                .filter(release -> release.version() == version)
                .map(release -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .contentLength(release.size())
                        .body((Resource) new FileSystemResource(release.image())))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record UpdateReport(String deviceId, String runningVersion,
                               Integer offeredVersion, String result, String detail) {}

    @PostMapping("/report")
    public ResponseEntity<Void> report(@RequestBody UpdateReport report) {
        if (report == null || report.deviceId() == null
                || !DEVICE_ID.matcher(report.deviceId()).matches()
                || report.result() == null || !RESULTS.contains(report.result())
                || report.runningVersion() == null
                || !RUNNING_VERSION.matcher(report.runningVersion()).matches()
                || (report.detail() != null && !DETAIL.matcher(report.detail()).matches())
                || (report.offeredVersion() != null && report.offeredVersion() < 0)) {
            return ResponseEntity.badRequest().build();
        }
        if ("installed".equals(report.result())) {
            logger.info("Doorbell {} confirmed firmware {}", report.deviceId(),
                    report.runningVersion());
        } else {
            logger.warn("Doorbell {} firmware update {} (offered {}, running {}): {}",
                    report.deviceId(), report.result(), report.offeredVersion(),
                    report.runningVersion(), report.detail());
        }
        telemetry.recordFirmwareReport(report.deviceId(), report.runningVersion(),
                report.offeredVersion(), report.result(), report.detail());
        return ResponseEntity.noContent().build();
    }
}
