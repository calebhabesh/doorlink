package com.smartdoorbell.gateway.controller;

import com.smartdoorbell.gateway.service.DeviceTelemetryService;
import com.smartdoorbell.gateway.service.FirmwareReleaseService;
import com.smartdoorbell.gateway.service.HouseholdAuthService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = FirmwareController.class, properties = {
        "gateway.api.key=test-api-key"
})
class FirmwareControllerTest {
    private static final String SHA = "ab".repeat(32);

    @Autowired private MockMvc mockMvc;

    @MockBean private FirmwareReleaseService releases;
    @MockBean private DeviceTelemetryService telemetry;
    @MockBean private HouseholdAuthService householdAuthService;

    @TempDir Path directory;

    private FirmwareReleaseService.Release release(int version, byte[] bytes) throws Exception {
        Path image = directory.resolve("smart-doorbell-" + version + ".bin");
        Files.write(image, bytes);
        return new FirmwareReleaseService.Release(version, bytes.length, SHA,
                "abc123", "2026-12-01T00:00:00Z", image);
    }

    @Test
    void manifestNeedsTheDeviceKey() throws Exception {
        mockMvc.perform(get("/api/firmware/manifest"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/firmware/manifest").header("X-API-Key", "wrong"))
                .andExpect(status().isUnauthorized());
        verify(telemetry, never()).recordFirmwareCheck(anyString(), any());
    }

    @Test
    void manifestOffersThePublishedReleaseAndRecordsTheCheck() throws Exception {
        when(releases.current()).thenReturn(Optional.of(release(3, new byte[] {1, 2, 3})));

        mockMvc.perform(get("/api/firmware/manifest")
                        .param("deviceId", "front-door")
                        .param("running", "2")
                        .param("rolledBack", "0")
                        .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.size").value(3))
                .andExpect(jsonPath("$.url").value("/api/firmware/images/3"));
        verify(telemetry).recordFirmwareCheck("front-door", 0);
    }

    @Test
    void manifestIsEmptyWhenNothingIsPublished() throws Exception {
        when(releases.current()).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/firmware/manifest")
                        .param("deviceId", "front-door")
                        .header("X-API-Key", "test-api-key"))
                .andExpect(status().isNoContent());
    }

    @Test
    void manifestIgnoresAnUnsafeDeviceId() throws Exception {
        when(releases.current()).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/firmware/manifest")
                        .param("deviceId", "front door/../x")
                        .header("X-API-Key", "test-api-key"))
                .andExpect(status().isNoContent());
        verify(telemetry, never()).recordFirmwareCheck(anyString(), any());
    }

    @Test
    void imageIsServedWithItsExactLength() throws Exception {
        byte[] bytes = {(byte) 0xE9, 4, 5, 6, 7};
        when(releases.current()).thenReturn(Optional.of(release(4, bytes)));

        mockMvc.perform(get("/api/firmware/images/4").header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(header().longValue("Content-Length", 5))
                .andExpect(content().contentType("application/octet-stream"))
                .andExpect(content().bytes(bytes));
    }

    @Test
    void onlyTheCurrentImageIsServed() throws Exception {
        when(releases.current()).thenReturn(Optional.of(release(4, new byte[] {1})));

        mockMvc.perform(get("/api/firmware/images/3").header("X-API-Key", "test-api-key"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/firmware/images/4"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reportIsRecorded() throws Exception {
        mockMvc.perform(post("/api/firmware/report")
                        .header("X-API-Key", "test-api-key")
                        .contentType("application/json")
                        .content("""
                                {"deviceId":"front-door","runningVersion":"2","offeredVersion":3,
                                 "result":"failed","detail":"verify_failed"}"""))
                .andExpect(status().isNoContent());
        verify(telemetry).recordFirmwareReport("front-door", "2", 3, "failed",
                "verify_failed");
    }

    @Test
    void malformedReportsAreRejected() throws Exception {
        String[] bodies = {
                """
                {"deviceId":"front-door","runningVersion":"2","offeredVersion":3,"result":"hacked","detail":""}""",
                """
                {"deviceId":"front door","runningVersion":"2","offeredVersion":3,"result":"failed","detail":""}""",
                """
                {"deviceId":"front-door","runningVersion":"2","offeredVersion":3,"result":"failed","detail":"<script>"}""",
                """
                {"deviceId":"front-door","runningVersion":"","offeredVersion":3,"result":"failed","detail":""}""",
                """
                {"deviceId":"front-door","runningVersion":"2","offeredVersion":-1,"result":"failed","detail":""}""",
        };
        for (String body : bodies) {
            mockMvc.perform(post("/api/firmware/report")
                            .header("X-API-Key", "test-api-key")
                            .contentType("application/json")
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
        verify(telemetry, never()).recordFirmwareReport(anyString(), anyString(),
                anyInt(), anyString(), anyString());
    }

    @Test
    void theDeviceKeyCannotReachOtherFirmwareMethods() throws Exception {
        mockMvc.perform(post("/api/firmware/manifest").header("X-API-Key", "test-api-key"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/firmware/report").header("X-API-Key", "test-api-key"))
                .andExpect(status().isUnauthorized());
        verify(telemetry, never()).recordFirmwareReport(anyString(), anyString(),
                eq(3), anyString(), anyString());
    }
}
