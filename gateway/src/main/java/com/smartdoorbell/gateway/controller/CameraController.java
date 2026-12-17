package com.smartdoorbell.gateway.controller;

import com.smartdoorbell.gateway.service.camera.CameraProfile;
import com.smartdoorbell.gateway.service.camera.CameraTuningService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Camera settings for the doorbell's next photo. The doorbell (firmware 7 and
 * later) fetches /settings at the end of each visit with its X-API-Key. The
 * profile choice is changed with PUT /profile, for example from curl.
 */
@RestController
@RequestMapping("/api/camera")
public class CameraController {
    private static final Logger logger = LoggerFactory.getLogger(CameraController.class);
    private static final Pattern DEVICE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final CameraTuningService tuning;

    public CameraController(CameraTuningService tuning) {
        this.tuning = tuning;
    }

    /** A flat JSON object so the firmware's small parser can read it. */
    @GetMapping("/settings")
    public Map<String, Object> settings(
            @RequestParam(value = "deviceId", required = false) String deviceId,
            @RequestParam(value = "running", required = false) Integer running) {
        CameraProfile profile = tuning.offerForNextVisit();
        logger.info("Doorbell {} (firmware {}) gets camera profile {} ({}) for its next visit",
                deviceId != null && DEVICE_ID.matcher(deviceId).matches() ? deviceId : "?",
                running, profile.number(), profile.name());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profile", profile.number());
        body.put("name", profile.name());
        body.put("gainCeiling", profile.gainCeilingX16());
        body.put("maxExposureLines", profile.maxExposureLines());
        body.put("jpegQuality", profile.jpegQuality());
        body.put("frameSizeMode", profile.frameSizeMode());
        return body;
    }

    @GetMapping("/profile")
    public CameraTuningService.Status profile() {
        return tuning.status();
    }

    public record ProfileChoice(String profile) {}

    @PutMapping("/profile")
    public ResponseEntity<?> choose(@RequestBody(required = false) ProfileChoice choice) {
        return tuning.select(choice == null ? null : choice.profile())
                .<ResponseEntity<?>>map(status -> {
                    logger.info("Camera profile selection set to {}", status.selection());
                    return ResponseEntity.ok(status);
                })
                .orElseGet(() -> ResponseEntity.badRequest().body(Map.of(
                        "error", "profile must be one of the names below or \""
                                + CameraTuningService.ROTATE + "\"",
                        "profiles", names())));
    }

    private static List<String> names() {
        return CameraProfile.ALL.stream().map(CameraProfile::name).toList();
    }
}
