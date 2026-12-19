package com.smartdoorbell.gateway.controller;

import com.smartdoorbell.gateway.service.HouseholdAuthService;
import com.smartdoorbell.gateway.service.camera.CameraProfile;
import com.smartdoorbell.gateway.service.camera.CameraTuningService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = CameraController.class, properties = {
        "gateway.api.key=test-api-key"
})
class CameraControllerTest {
    @Autowired private MockMvc mockMvc;

    @MockBean private CameraTuningService tuning;
    @MockBean private HouseholdAuthService householdAuthService;

    @Test
    void settingsNeedTheDeviceKey() throws Exception {
        mockMvc.perform(get("/api/camera/settings"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put("/api/camera/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profile\":\"rotate\"}"))
                .andExpect(status().isUnauthorized());
        verify(tuning, never()).offerForNextVisit();
        verify(tuning, never()).select(any());
    }

    @Test
    void settingsAreAFlatObjectTheFirmwareCanParse() throws Exception {
        when(tuning.offerForNextVisit()).thenReturn(CameraProfile.byName("fast").orElseThrow());

        mockMvc.perform(get("/api/camera/settings")
                        .param("deviceId", "front-door")
                        .param("running", "7")
                        .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"profile\":2,\"name\":\"fast\","
                        + "\"gainCeiling\":96,\"maxExposureLines\":438,"
                        + "\"jpegQuality\":10,\"frameSizeMode\":0}",
                        true));
    }

    @Test
    void xgaFastProfileEmitsFrameSizeModeOneAndCanBeSelected() throws Exception {
        when(tuning.offerForNextVisit()).thenReturn(CameraProfile.byName("xga-fast").orElseThrow());
        when(tuning.select("xga-fast")).thenReturn(Optional.of(
                new CameraTuningService.Status("xga-fast", 5, null, null,
                        CameraProfile.ALL)));

        mockMvc.perform(get("/api/camera/settings")
                        .param("deviceId", "front-door")
                        .param("running", "8")
                        .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"profile\":5,\"name\":\"xga-fast\","
                        + "\"gainCeiling\":96,\"maxExposureLines\":316,"
                        + "\"jpegQuality\":10,\"frameSizeMode\":1}",
                        true));

        mockMvc.perform(put("/api/camera/profile")
                        .header("X-API-Key", "test-api-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profile\":\"xga-fast\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selection").value("xga-fast"))
                .andExpect(jsonPath("$.profiles.length()").value(CameraProfile.ALL.size()));
    }

    @Test
    void profileCanBeChosenWithTheDeviceKey() throws Exception {
        when(tuning.select("rotate")).thenReturn(Optional.of(
                new CameraTuningService.Status("rotate", null, null, null,
                        CameraProfile.ALL)));

        mockMvc.perform(put("/api/camera/profile")
                        .header("X-API-Key", "test-api-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profile\":\"rotate\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selection").value("rotate"))
                .andExpect(jsonPath("$.profiles.length()").value(CameraProfile.ALL.size()));
    }

    @Test
    void unknownProfileIsRejectedWithTheValidNames() throws Exception {
        when(tuning.select("blurry")).thenReturn(Optional.empty());

        mockMvc.perform(put("/api/camera/profile")
                        .header("X-API-Key", "test-api-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profile\":\"blurry\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.profiles[0]").value("baseline"));
    }
}
