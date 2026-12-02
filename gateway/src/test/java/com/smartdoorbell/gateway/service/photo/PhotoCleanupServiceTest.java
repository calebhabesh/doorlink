package com.smartdoorbell.gateway.service.photo;

import com.smartdoorbell.gateway.entity.Event;
import com.smartdoorbell.gateway.repository.EventRepository;
import com.smartdoorbell.gateway.service.MinioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PhotoCleanupServiceTest {

    @Mock
    private MinioService minioService;

    @Mock
    private EventRepository eventRepository;

    @Mock
    private ApplicationEventPublisher publisher;

    private PhotoCleanupService service;

    @BeforeEach
    void setUp() {
        service = new PhotoCleanupService(minioService, eventRepository, publisher);
    }

    @Test
    void storesTheCleanedPhotoBesideTheOriginalAndAnnouncesIt() throws Exception {
        when(eventRepository.findById(7L)).thenReturn(Optional.of(press("abc-1-image.jpg")));
        when(minioService.readBytes("abc-1-image.jpg"))
                .thenReturn(jpeg(StripedPhotos.darkWithColumnStripes(1)));

        service.clean(7L);

        ArgumentCaptor<byte[]> stored = ArgumentCaptor.forClass(byte[].class);
        verify(minioService).uploadBytes(eq("abc-1-image-clean.jpg"), stored.capture(),
                eq("image/jpeg"));
        assertNotNull(ImageIO.read(new ByteArrayInputStream(stored.getValue())));
        ArgumentCaptor<Float> before = ArgumentCaptor.forClass(Float.class);
        ArgumentCaptor<Float> after = ArgumentCaptor.forClass(Float.class);
        verify(eventRepository).recordPhotoCleanup(eq(7L), eq("abc-1-image-clean.jpg"),
                before.capture(), after.capture());
        assertTrue(after.getValue() < before.getValue());
        verify(publisher).publishEvent(new PhotoCleanedEvent(7L));
    }

    @Test
    void recordsAPhotoWithoutDarkAreasAsNeedingNoCleanup() throws Exception {
        when(eventRepository.findById(7L)).thenReturn(Optional.of(press("abc-1-image.jpg")));
        when(minioService.readBytes("abc-1-image.jpg"))
                .thenReturn(jpeg(StripedPhotos.bright()));

        service.clean(7L);

        verify(minioService, never()).uploadBytes(anyString(), any(), anyString());
        verify(eventRepository).recordPhotoCleanup(eq(7L), eq("abc-1-image.jpg"),
                isNull(), isNull());
        verify(publisher).publishEvent(new PhotoCleanedEvent(7L));
    }

    @Test
    void skipsPressesWithoutAStoredPhoto() throws Exception {
        when(eventRepository.findById(7L))
                .thenReturn(Optional.of(press(Event.PENDING_IMAGE_KEY)));

        service.clean(7L);

        verify(minioService, never()).readBytes(anyString());
        verify(eventRepository, never()).recordPhotoCleanup(anyLong(), any(), any(), any());
    }

    @Test
    void leavesAMissingPhotoForTheNextStartup() throws Exception {
        when(eventRepository.findById(7L)).thenReturn(Optional.of(press("abc-1-image.jpg")));

        service.clean(7L);

        verify(eventRepository, never()).recordPhotoCleanup(anyLong(), any(), any(), any());
        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void cleansStoredPhotosInTheBackgroundAtStartup() throws Exception {
        when(eventRepository.findIdsAwaitingPhotoCleanup(Event.PENDING_IMAGE_KEY))
                .thenReturn(List.of(7L));
        when(eventRepository.findById(7L)).thenReturn(Optional.of(press("abc-1-image.jpg")));
        when(minioService.readBytes("abc-1-image.jpg"))
                .thenReturn(jpeg(StripedPhotos.bright()));

        service.cleanStoredPhotos();

        verify(eventRepository, timeout(5000)).recordPhotoCleanup(eq(7L),
                eq("abc-1-image.jpg"), isNull(), isNull());
    }

    @Test
    void namesTheCleanedCopyAfterTheOriginal() {
        assertEquals("abc-1-image-clean.jpg", PhotoCleanupService.cleanKeyFor("abc-1-image.jpg"));
        assertEquals("abc-clean.jpg", PhotoCleanupService.cleanKeyFor("abc"));
    }

    private static Event press(String imageKey) {
        return new Event("abc-1", LocalDateTime.now(), "DOORBELL_PRESS", imageKey, null);
    }

    private static byte[] jpeg(BufferedImage image) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", bytes);
        return bytes.toByteArray();
    }
}
