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
    // Must accept every detail main/services/ota_service.cpp can send, such as
    // "self_test_passed:cam_1820ms:awb_0563_0400_0699". A new image's self-test
    // needs this report acknowledged, so rejecting it makes the doorbell roll back.
    private static final Pattern DETAIL = Pattern.compile("[a-z0-9_:]{0,64}");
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
        String invalid = invalidField(report);
        if (invalid != null) {
            logger.warn("Rejected a firmware report with an invalid {}; a doorbell "
                    + "confirming a new version will roll it back: {}",
                    invalid, printable(report));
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

    /** The first field that fails validation, or null if the report is valid. */
    private static String invalidField(UpdateReport report) {
        if (report.deviceId() == null || !DEVICE_ID.matcher(report.deviceId()).matches()) {
            return "deviceId";
        }
        if (report.result() == null || !RESULTS.contains(report.result())) {
            return "result";
        }
        if (report.runningVersion() == null
                || !RUNNING_VERSION.matcher(report.runningVersion()).matches()) {
            return "runningVersion";
        }
        if (report.detail() != null && !DETAIL.matcher(report.detail()).matches()) {
            return "detail";
        }
        if (report.offeredVersion() != null && report.offeredVersion() < 0) {
            return "offeredVersion";
        }
        return null;
    }

    /** One bounded line of printable ASCII, so a bad report cannot forge log lines. */
    private static String printable(UpdateReport report) {
        String text = report.toString().replaceAll("[^\\x20-\\x7e]", "?");
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }
}
