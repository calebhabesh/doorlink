package com.smartdoorbell.gateway.controller;

import com.smartdoorbell.gateway.config.MqttGateway;
import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.repository.VisitorRecordingRepository;
import com.smartdoorbell.gateway.repository.VisitorSessionRepository;
import com.smartdoorbell.gateway.service.DeviceTelemetryService;
import com.smartdoorbell.gateway.service.EventAlertService;
import com.smartdoorbell.gateway.service.MinioService;
import com.smartdoorbell.gateway.service.VisitorSessionService;
import com.smartdoorbell.gateway.service.HouseholdAuthService;
import com.smartdoorbell.gateway.service.photo.PhotoCleanupService;
import com.smartdoorbell.gateway.service.voice.VoiceCleanupService;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.entity.VisitorSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.Optional;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@WebMvcTest(controllers = EventController.class, properties = "gateway.api.key=test-api-key")
@ExtendWith(OutputCaptureExtension.class)
public class EventControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MinioService minioService;

    @MockBean
    private EventRepository eventRepository;

    @MockBean
    private VisitorSessionRepository visitorSessionRepository;

    @MockBean
    private VisitorRecordingRepository visitorRecordingRepository;

    @MockBean
    private MqttGateway mqttGateway;
    
    @MockBean
    private EventAlertService eventAlertService;

    @MockBean
    private DeviceTelemetryService deviceTelemetryService;

    @MockBean
    private VisitorSessionService visitorSessionService;

    @MockBean
    private HouseholdAuthService householdAuthService;

    @MockBean
    private PhotoCleanupService photoCleanupService;

    @MockBean
    private VoiceCleanupService voiceCleanupService;

    @BeforeEach
    void persistSessions() {
        when(visitorSessionRepository.save(any(VisitorSession.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    public void testUploadEventWithAudio() throws Exception {
        MockMultipartFile imageFile = new MockMultipartFile(
                "image",
                "test.jpg",
                "image/jpeg",
                "test image content".getBytes()
        );
        
        MockMultipartFile audioFile = new MockMultipartFile(
                "audio",
                "test.wav",
                "audio/wav",
                wav(1200)
        );

        when(minioService.uploadFile(imageFile,
                "0123456789abcdef0123456789abcdef-image"))
                .thenReturn("random-uuid.jpg");
        when(minioService.uploadFile(audioFile,
                "0123456789abcdef0123456789abcdef-visitor"))
                .thenReturn("random-uuid.wav");
        when(eventRepository.save(any())).thenReturn(new Event());
        when(visitorRecordingRepository.save(any())).thenAnswer(invocation -> {
            VisitorRecording saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 11L);
            return saved;
        });

        mockMvc.perform(multipart("/api/events")
                .file(imageFile)
                .file(audioFile)
                .param("eventType", "DOORBELL_PRESS")
                .param("eventId", "0123456789abcdef0123456789abcdef")
                .param("deviceId", "front-door")
                .param("firmwareVersion", "1.0.0")
                .param("wifiRssiDbm", "-54")
                .param("batteryMillivolts", "4028")
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());

        verify(minioService).uploadFile(imageFile,
                "0123456789abcdef0123456789abcdef-image");
        verify(photoCleanupService).submit(any());
        verify(minioService).uploadFile(audioFile,
                "0123456789abcdef0123456789abcdef-visitor");
        verify(voiceCleanupService).submit(11L);
        verify(mqttGateway).sendToMqtt(anyString(), eq("doorbell/events"));
        verify(eventAlertService).completeUpload(
                "0123456789abcdef0123456789abcdef", "DOORBELL_PRESS");
        verify(deviceTelemetryService).record("front-door", "1.0.0",
                "DOORBELL_PRESS", "0123456789abcdef0123456789abcdef",
                "0123456789abcdef0123456789abcdef", -54, 4028);
    }

    private static byte[] wav(int durationMs) {
        int dataLength = durationMs * 32;
        ByteBuffer wav = ByteBuffer.allocate(44 + dataLength).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes()).putInt(36 + dataLength).put("WAVE".getBytes());
        wav.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1);
        wav.putInt(16000).putInt(32000).putShort((short) 2).putShort((short) 16);
        wav.put("data".getBytes()).putInt(dataLength);
        return wav.array();
    }

    @Test
    public void testAuthenticatedEarlyTrigger() throws Exception {
        LocalDateTime triggeredAt = LocalDateTime.of(2026, 8, 5, 12, 0);
        when(eventAlertService.trigger(
                "0123456789abcdef0123456789abcdef", "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        "0123456789abcdef0123456789abcdef", true, triggeredAt));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"0123456789abcdef0123456789abcdef",
                         "eventType":"DOORBELL_PRESS","deviceId":"front-door",
                         "firmwareVersion":"1.0.0","wifiRssiDbm":-52,
                         "batteryMillivolts":3980}
                        """)
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true));

        verify(deviceTelemetryService).record("front-door", "1.0.0",
                "DOORBELL_PRESS", "0123456789abcdef0123456789abcdef",
                "0123456789abcdef0123456789abcdef", -52, 3980);
    }

    @Test
    public void testRepressTriggersWholeHomeChimeByPressId() throws Exception {
        String sessionId = "0123456789abcdef0123456789abcdef";
        String pressId = sessionId + "-2";
        LocalDateTime triggeredAt = LocalDateTime.of(2026, 8, 16, 7, 0);
        when(eventAlertService.trigger(pressId, "DOORBELL_REPRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        pressId, true, triggeredAt));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_REPRESS",
                         "deviceId":"front-door","firmwareVersion":"1.0.0"}
                        """.formatted(pressId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId));

        verify(eventAlertService).trigger(pressId, "DOORBELL_REPRESS", true);
    }

    @Test
    public void testDelayedRepressIsPersistedWithoutDispatchingAlerts() throws Exception {
        String sessionId = "0123456789abcdef0123456789abcdef";
        String pressId = sessionId + "-3";
        LocalDateTime triggeredAt = LocalDateTime.of(2026, 8, 16, 7, 1);
        when(eventAlertService.trigger(pressId, "DOORBELL_REPRESS", false))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        pressId, true, triggeredAt));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_REPRESS",
                         "deviceId":"front-door","firmwareVersion":"1.0.0",
                         "dispatchAlerts":false}
                        """.formatted(pressId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId));

        verify(eventAlertService).trigger(pressId, "DOORBELL_REPRESS", false);
    }

    @Test
    public void testEarlyTriggerRequiresApiKey() throws Exception {
        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"0123456789abcdef0123456789abcdef",
                         "eventType":"DOORBELL_PRESS"}
                        """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testEventHistoryRequiresAnEnrolledBrowser() throws Exception {
        mockMvc.perform(get("/api/events"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    public void testRepeatedUploadReturnsExistingEventWithoutStoringOrNotifying() throws Exception {
        String eventId = "0123456789abcdef0123456789abcdef";
        Event existing = new Event(eventId, LocalDateTime.now(),
                "DOORBELL_PRESS", "existing-image.jpg", null);
        when(eventRepository.findByEventId(eventId))
                .thenReturn(Optional.of(existing));
        MockMultipartFile imageFile = new MockMultipartFile(
                "image", "test.jpg", "image/jpeg", "jpeg".getBytes());

        mockMvc.perform(multipart("/api/events")
                .file(imageFile)
                .param("eventType", "DOORBELL_PRESS")
                .param("eventId", eventId)
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());

        verify(minioService, never()).uploadFile(any(), any());
        verify(eventAlertService, never()).completeUpload(any(), any());
        verify(photoCleanupService, never()).submit(any());
    }

    @Test
    public void testEarlyTriggerRejectsNonProductionEventType() throws Exception {
        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"0123456789abcdef0123456789abcdef",
                         "eventType":"DIAGNOSTIC_UPLOAD"}
                        """)
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isBadRequest());
    }

    @Test
    public void testShortPressCompletesWithoutCreatingAudio() throws Exception {
        String pressId = "0123456789abcdef0123456789abcdef-2";
        Event press = new Event(pressId, LocalDateTime.now(),
                "DOORBELL_REPRESS", Event.PENDING_IMAGE_KEY, null);
        when(eventRepository.findByEventId(pressId)).thenReturn(Optional.of(press));

        mockMvc.perform(post("/api/events/presses/{pressId}/complete", pressId)
                        .contentType("application/json")
                        .content("{\"durationMs\":640}")
                        .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());

        assertEquals("SHORT_PRESS", press.getLifecycleState());
        assertEquals(640, press.getPressDurationMs());
        verify(eventRepository).save(press);
        verify(minioService, never()).uploadFile(any(), any());
    }

    @Test
    public void testTriggerCarriesTheDoorbellsSessionEnd() throws Exception {
        String sessionId = "0123456789abcdef0123456789abcdef";
        when(eventAlertService.trigger(sessionId, "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        sessionId, true, LocalDateTime.now()));

        LocalDateTime before = LocalDateTime.now();
        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_PRESS",
                         "deviceId":"front-door","firmwareVersion":"2",
                         "sessionEndsInMs":56400}
                        """.formatted(sessionId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());
        LocalDateTime after = LocalDateTime.now();

        ArgumentCaptor<VisitorSession> saved = ArgumentCaptor.forClass(VisitorSession.class);
        verify(visitorSessionRepository, atLeastOnce()).save(saved.capture());
        LocalDateTime end = saved.getValue().getDeviceEndsAt();
        assertTrue(!end.isBefore(before.plusNanos(56_400_000_000L))
                && !end.isAfter(after.plusNanos(56_400_000_000L)), String.valueOf(end));
    }

    @Test
    public void testSessionEndReportUpdatesTheSession() throws Exception {
        String sessionId = "0123456789abcdef0123456789abcdef";
        VisitorSession session = new VisitorSession(sessionId, LocalDateTime.now());
        when(visitorSessionRepository.findBySessionId(sessionId))
                .thenReturn(Optional.of(session));

        mockMvc.perform(post("/api/events/sessions/" + sessionId + "/deadline")
                .contentType("application/json")
                .content("{\"endsInMs\":36000}")
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isNoContent());

        assertTrue(session.getDeviceEndsAt().isAfter(LocalDateTime.now().plusSeconds(35)));
        verify(visitorSessionRepository).save(session);
    }

    @Test
    public void testSessionEndReportIsValidated() throws Exception {
        String sessionId = "0123456789abcdef0123456789abcdef";
        String url = "/api/events/sessions/" + sessionId + "/deadline";
        VisitorSession closed = new VisitorSession(sessionId, LocalDateTime.now());
        closed.close(LocalDateTime.now());
        when(visitorSessionRepository.findBySessionId(sessionId))
                .thenReturn(Optional.of(closed));

        for (String body : new String[] {"{\"endsInMs\":0}", "{\"endsInMs\":90001}", "{}"}) {
            mockMvc.perform(post(url).contentType("application/json").content(body)
                    .header("X-API-Key", "test-api-key"))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post(url).contentType("application/json")
                .content("{\"endsInMs\":1000}").header("X-API-Key", "test-api-key"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/events/sessions/unknown-session/deadline")
                .contentType("application/json")
                .content("{\"endsInMs\":1000}").header("X-API-Key", "test-api-key"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(url).contentType("application/json")
                .content("{\"endsInMs\":1000}"))
                .andExpect(status().isUnauthorized());
        assertNull(closed.getDeviceEndsAt());
    }

    private Event uploadPhoto(String... cameraParams) throws Exception {
        String eventId = "fedcba9876543210fedcba9876543210";
        MockMultipartFile imageFile = new MockMultipartFile(
                "image", "test.jpg", "image/jpeg", "jpeg".getBytes());
        when(minioService.uploadFile(any(), eq(eventId + "-image")))
                .thenReturn(eventId + "-image.jpg");
        when(eventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        var request = multipart("/api/events")
                .file(imageFile)
                .param("eventType", "DOORBELL_PRESS")
                .param("eventId", eventId)
                .param("firmwareVersion", "7")
                .header("X-API-Key", "test-api-key");
        for (int i = 0; i + 1 < cameraParams.length; i += 2) {
            request.param(cameraParams[i], cameraParams[i + 1]);
        }
        mockMvc.perform(request).andExpect(status().isOk());

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(eventRepository, atLeastOnce()).save(saved.capture());
        return saved.getValue();
    }

    @Test
    public void testPhotoUploadStoresTheCameraSettingsItWasTakenWith() throws Exception {
        Event event = uploadPhoto("cameraProfile", "2", "exposureLines", "438",
                "sensorGainX16", "77");

        assertEquals(2, event.getCameraProfile());
        assertEquals(438, event.getExposureLines());
        assertEquals(77, event.getSensorGainX16());
    }

    @Test
    public void testFirmware6UploadWithoutCameraSettingsIsStillAccepted() throws Exception {
        Event event = uploadPhoto();

        assertEquals("fedcba9876543210fedcba9876543210-image.jpg", event.getImageKey());
        assertNull(event.getCameraProfile());
        assertNull(event.getExposureLines());
        assertNull(event.getSensorGainX16());
        verify(photoCleanupService).submit(any());
    }

    @Test
    public void testOutOfRangeCameraSettingsAreDroppedNotRejected() throws Exception {
        Event event = uploadPhoto("cameraProfile", "300", "exposureLines", "0",
                "sensorGainX16", "4");

        assertNull(event.getCameraProfile());
        assertNull(event.getExposureLines());
        assertNull(event.getSensorGainX16());
    }

    @Test
    public void testTriggerInvokesFastDispatchBeforeDatabaseReads() throws Exception {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(eventAlertService.trigger(eventId, "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        eventId, true, LocalDateTime.now()));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_PRESS"}
                        """.formatted(eventId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());

        InOrder order = inOrder(eventAlertService, visitorSessionRepository, eventRepository);
        order.verify(eventAlertService).dispatchFastIfNew(eventId, "DOORBELL_PRESS", true);
        order.verify(visitorSessionRepository).findBySessionId(eventId);
        order.verify(eventRepository).findByEventId(eventId);
        order.verify(eventAlertService).trigger(eventId, "DOORBELL_PRESS", true);
    }

    @Test
    public void testTriggerPersistsAndLogsValidV8Telemetry(CapturedOutput output) throws Exception {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(eventAlertService.trigger(eventId, "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        eventId, true, LocalDateTime.now()));
        when(eventRepository.save(any(Event.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_PRESS",
                         "deviceId":"front-door","firmwareVersion":"8",
                         "bootToAppMs":185,"batteryReadMs":2,
                         "cameraInitMs":110,"cameraCaptureMs":420,
                         "wifiConnectMs":480,"pressToTriggerMs":1045,
                         "wifiAuthMode":" WPA2_PSK ","overlapAttenDb":9,
                         "telemetryFlags":34}
                        """.formatted(eventId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true));

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(eventRepository).save(saved.capture());
        Event press = saved.getValue();
        assertEquals(185, press.getBootToAppMs());
        assertEquals(2, press.getBatteryReadMs());
        assertEquals(110, press.getCameraInitMs());
        assertEquals(420, press.getCameraCaptureMs());
        assertEquals(480, press.getWifiConnectMs());
        assertEquals(1045, press.getPressToTriggerMs());
        assertEquals("WPA2_PSK", press.getWifiAuthMode());
        assertEquals(9, press.getOverlapAttenDb());
        assertEquals(34, press.getTelemetryFlags());
        assertTrue(output.getOut().contains(
                "Trigger telemetry pressId=" + eventId
                        + " boot=185ms bat=2ms camInit=110ms camTotal=420ms wifi=480ms"
                        + " pressToTrigger=1045ms auth=WPA2_PSK overlap=9dB flags=0x22"),
                output.getOut());
    }

    @Test
    public void testOutOfRangeTriggerTelemetryIsDroppedNotRejected() throws Exception {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(eventAlertService.trigger(eventId, "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        eventId, true, LocalDateTime.now()));
        when(eventRepository.save(any(Event.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_PRESS",
                         "bootToAppMs":60001,"batteryReadMs":-1,
                         "cameraInitMs":15001,"cameraCaptureMs":15001,
                         "wifiConnectMs":30001,"pressToTriggerMs":-10,
                         "wifiAuthMode":"bad/mode!","overlapAttenDb":25,
                         "telemetryFlags":-1}
                        """.formatted(eventId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(eventRepository).save(saved.capture());
        Event press = saved.getValue();
        assertNull(press.getBootToAppMs());
        assertNull(press.getBatteryReadMs());
        assertNull(press.getCameraInitMs());
        assertNull(press.getCameraCaptureMs());
        assertNull(press.getWifiConnectMs());
        assertNull(press.getPressToTriggerMs());
        assertNull(press.getWifiAuthMode());
        assertNull(press.getOverlapAttenDb());
        assertNull(press.getTelemetryFlags());
    }

    @Test
    public void testTriggerBackfillsTelemetryOnExistingEventLackingTelemetry() throws Exception {
        String eventId = "0123456789abcdef0123456789abcdef";
        Event existing = new Event(eventId, LocalDateTime.now(),
                "DOORBELL_PRESS", Event.PENDING_IMAGE_KEY, null);
        when(eventRepository.findByEventId(eventId)).thenReturn(Optional.of(existing));
        when(eventAlertService.trigger(eventId, "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        eventId, false, LocalDateTime.now()));
        when(eventRepository.save(any(Event.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_PRESS",
                         "cameraCaptureMs":390,"wifiAuthMode":"WPA3_PSK",
                         "overlapAttenDb":12,"telemetryFlags":8}
                        """.formatted(eventId))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pressCreated").value(false));

        verify(eventRepository).save(existing);
        assertEquals(390, existing.getCameraCaptureMs());
        assertEquals("WPA3_PSK", existing.getWifiAuthMode());
        assertEquals(12, existing.getOverlapAttenDb());
        assertEquals(8, existing.getTelemetryFlags());
    }

    @Test
    public void testTriggerPersistsAndLogsFirmware12WifiDetail(CapturedOutput output)
            throws Exception {
        // Exactly what main/wifi_connect_detail.h writes (see its host test).
        String detail = "ap=2451,rssi=-58,fails=1,tried=6407,reason=2,tried_rssi=-71,after=312";
        Event press = triggerWithWifiDetail(detail);

        assertEquals(detail, press.getWifiDetail());
        assertTrue(output.getOut().contains(" flags=0x44 wifiDetail=" + detail),
                output.getOut());
    }

    @Test
    public void testInvalidWifiDetailIsDroppedWithoutLosingThePress() throws Exception {
        Event press = triggerWithWifiDetail("ap=2451 <b>");

        assertNull(press.getWifiDetail());
        assertEquals(2250, press.getWifiConnectMs());
        assertEquals(68, press.getTelemetryFlags());
    }

    private Event triggerWithWifiDetail(String detail) throws Exception {
        String eventId = "0123456789abcdef0123456789abcdef";
        when(eventAlertService.trigger(eventId, "DOORBELL_PRESS", true))
                .thenReturn(new EventAlertService.TriggerOutcome(
                        eventId, true, LocalDateTime.now()));
        when(eventRepository.save(any(Event.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        mockMvc.perform(post("/api/events/trigger")
                .contentType("application/json")
                .content("""
                        {"eventId":"%s","eventType":"DOORBELL_PRESS",
                         "deviceId":"front-door","firmwareVersion":"12",
                         "wifiConnectMs":2250,"telemetryFlags":68,
                         "wifiDetail":"%s"}
                        """.formatted(eventId, detail))
                .header("X-API-Key", "test-api-key"))
                .andExpect(status().isOk());

        ArgumentCaptor<Event> saved = ArgumentCaptor.forClass(Event.class);
        verify(eventRepository).save(saved.capture());
        return saved.getValue();
    }
}
