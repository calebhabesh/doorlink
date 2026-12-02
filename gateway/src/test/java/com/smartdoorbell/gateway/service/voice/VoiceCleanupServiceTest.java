package com.smartdoorbell.gateway.service.voice;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.repository.VisitorRecordingRepository;
import com.smartdoorbell.gateway.service.MinioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.pcm;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.plus;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.speech;
import static com.smartdoorbell.gateway.service.voice.SyntheticVoices.whiteNoise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VoiceCleanupServiceTest {

    private static final String KEY = "abc-1-visitor.wav";
    private static final String CLEAN_KEY = "abc-1-visitor-clean-v1.wav";

    @Mock
    private MinioService minioService;

    @Mock
    private VisitorRecordingRepository recordingRepository;

    @Mock
    private ApplicationEventPublisher publisher;

    private VoiceCleanupService service;

    @BeforeEach
    void setUp() {
        service = new VoiceCleanupService(minioService, recordingRepository, publisher);
    }

    @Test
    void storesTheCleanedRecordingBesideTheOriginalAndAnnouncesIt() {
        when(recordingRepository.findById(11L)).thenReturn(Optional.of(recording()));
        when(minioService.readBytes(KEY)).thenReturn(noisyVoice());

        service.clean(11L);

        ArgumentCaptor<byte[]> stored = ArgumentCaptor.forClass(byte[].class);
        verify(minioService).uploadBytes(eq(CLEAN_KEY), stored.capture(), eq("audio/wav"));
        assertNotNull(Wav.read(stored.getValue()));
        ArgumentCaptor<Float> noiseBefore = ArgumentCaptor.forClass(Float.class);
        ArgumentCaptor<Float> noiseAfter = ArgumentCaptor.forClass(Float.class);
        ArgumentCaptor<Float> speechBefore = ArgumentCaptor.forClass(Float.class);
        ArgumentCaptor<Float> speechAfter = ArgumentCaptor.forClass(Float.class);
        verify(recordingRepository).recordVoiceCleanup(eq(11L), eq(CLEAN_KEY),
                noiseBefore.capture(), noiseAfter.capture(), speechBefore.capture(),
                speechAfter.capture(), eq(VoiceCleanupService.FILTER_VERSION));
        assertTrue(speechAfter.getValue() - noiseAfter.getValue()
                > speechBefore.getValue() - noiseBefore.getValue());
        verify(publisher).publishEvent(new VoiceCleanedEvent(11L));
        verify(minioService, never()).deleteFile(anyString());
    }

    @Test
    void replacesACopyMadeByAnOlderFilterAndDeletesIt() {
        VisitorRecording recording = recording();
        ReflectionTestUtils.setField(recording, "cleanAudioKey", "abc-1-visitor-clean-v0.wav");
        ReflectionTestUtils.setField(recording, "voiceCleanupVersion", 0);
        when(recordingRepository.findById(11L)).thenReturn(Optional.of(recording));
        when(minioService.readBytes(KEY)).thenReturn(noisyVoice());

        service.clean(11L);

        verify(recordingRepository).recordVoiceCleanup(eq(11L), eq(CLEAN_KEY),
                any(), any(), any(), any(), eq(VoiceCleanupService.FILTER_VERSION));
        verify(minioService).deleteFile("abc-1-visitor-clean-v0.wav");
    }

    @Test
    void skipsARecordingAlreadyCleanedByThisFilter() {
        VisitorRecording recording = recording();
        ReflectionTestUtils.setField(recording, "cleanAudioKey", CLEAN_KEY);
        ReflectionTestUtils.setField(recording, "voiceCleanupVersion",
                VoiceCleanupService.FILTER_VERSION);
        when(recordingRepository.findById(11L)).thenReturn(Optional.of(recording));

        service.clean(11L);

        verify(minioService, never()).readBytes(anyString());
        verifyNothingRecorded();
    }

    @Test
    void leavesAMissingRecordingForTheNextStartup() {
        when(recordingRepository.findById(11L)).thenReturn(Optional.of(recording()));

        service.clean(11L);

        verifyNothingRecorded();
        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void leavesARecordingInAnotherFormatAlone() {
        when(recordingRepository.findById(11L)).thenReturn(Optional.of(recording()));
        when(minioService.readBytes(KEY)).thenReturn(new byte[] {1, 2, 3});

        service.clean(11L);

        verify(minioService, never()).uploadBytes(anyString(), any(), anyString());
        verifyNothingRecorded();
    }

    @Test
    void cleansStoredRecordingsInTheBackgroundAtStartup() {
        when(recordingRepository.findIdsAwaitingVoiceCleanup(VoiceCleanupService.FILTER_VERSION))
                .thenReturn(List.of(11L));
        when(recordingRepository.findById(11L)).thenReturn(Optional.of(recording()));
        when(minioService.readBytes(KEY)).thenReturn(noisyVoice());

        service.cleanStoredRecordings();

        verify(recordingRepository, timeout(5000)).recordVoiceCleanup(eq(11L), eq(CLEAN_KEY),
                any(), any(), any(), any(), eq(VoiceCleanupService.FILTER_VERSION));
    }

    @Test
    void namesTheCleanedCopyAfterTheOriginal() {
        assertEquals(CLEAN_KEY, VoiceCleanupService.cleanKeyFor(KEY));
        assertEquals("abc-clean-v1.wav", VoiceCleanupService.cleanKeyFor("abc"));
    }

    private void verifyNothingRecorded() {
        verify(recordingRepository, never()).recordVoiceCleanup(anyLong(), any(), any(), any(),
                any(), any(), anyInt());
    }

    private static VisitorRecording recording() {
        Event press = new Event("abc-1", LocalDateTime.now(), "DOORBELL_PRESS", null, KEY);
        return new VisitorRecording("abc-1-visitor", press, KEY, 2000, LocalDateTime.now());
    }

    private static byte[] noisyVoice() {
        return Wav.write(pcm(plus(speech(2, -30), whiteNoise(2, -55, 1))));
    }
}
