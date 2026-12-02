package com.smartdoorbell.gateway.service;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.entity.IntercomMessage;
import com.smartdoorbell.gateway.entity.SystemSettings;
import com.smartdoorbell.gateway.entity.VisitorRecording;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.repository.SystemSettingsRepository;
import com.smartdoorbell.gateway.repository.VisitorSessionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RetentionServiceTest {

    @Mock private EventRepository eventRepository;
    @Mock private MinioService minioService;
    @Mock private SystemSettingsRepository settingsRepository;
    @Mock private VisitorSessionRepository sessionRepository;

    @Test
    void deletesEveryStoredFileOfAnExpiredVisit() {
        LocalDateTime then = LocalDateTime.now().minusDays(40);
        Event press = new Event("abc-1", then, "DOORBELL_PRESS", "abc-1-image.jpg", null);
        ReflectionTestUtils.setField(press, "cleanImageKey", "abc-1-image-clean-v2.jpg");
        VisitorRecording recording = new VisitorRecording("abc-1-visitor", press,
                "abc-1-visitor.wav", 3000, then);
        ReflectionTestUtils.setField(recording, "cleanAudioKey", "abc-1-visitor-clean-v3.wav");
        press.addVisitorRecording(recording);
        press.getIntercomMessages().add(new IntercomMessage("reply-1", press, "HOMEOWNER",
                "reply-1.wav", 2000, then));
        when(settingsRepository.findById(1L)).thenReturn(Optional.of(new SystemSettings(30, null, null)));
        when(eventRepository.findByTimestampBefore(any())).thenReturn(List.of(press));

        new RetentionService(eventRepository, minioService, settingsRepository, sessionRepository)
                .performCleanup();

        verify(minioService).deleteFile("abc-1-image.jpg");
        verify(minioService).deleteFile("abc-1-image-clean-v2.jpg");
        verify(minioService).deleteFile("abc-1-visitor.wav");
        verify(minioService).deleteFile("abc-1-visitor-clean-v3.wav");
        verify(minioService).deleteFile("reply-1.wav");
        verify(eventRepository).delete(press);
    }
}
