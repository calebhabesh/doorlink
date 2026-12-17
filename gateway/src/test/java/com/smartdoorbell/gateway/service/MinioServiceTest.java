package com.smartdoorbell.gateway.service;

import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.ListObjectsV2Request;
import com.amazonaws.services.s3.model.ListObjectsV2Result;
import com.amazonaws.services.s3.model.S3ObjectSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class MinioServiceTest {

    @Mock
    private AmazonS3 amazonS3;

    @Mock
    private MultipartFile multipartFile;

    private MinioService minioService;

    @BeforeEach
    public void setup() {
        minioService = new MinioService(amazonS3);
        minioService.setBucketName("test-bucket");
    }

    @Test
    public void testUploadFile() throws Exception {
        when(multipartFile.getInputStream()).thenReturn(new ByteArrayInputStream("test data".getBytes()));
        when(multipartFile.getOriginalFilename()).thenReturn("test.jpg");
        when(multipartFile.getContentType()).thenReturn("image/jpeg");
        when(multipartFile.getSize()).thenReturn(9L);

        when(amazonS3.doesBucketExistV2("test-bucket")).thenReturn(true);

        String key = minioService.uploadFile(multipartFile);
        assertNotNull(key);
        verify(amazonS3, times(1)).putObject(eq("test-bucket"), any(String.class), any(InputStream.class), any());
    }

    @Test
    public void fileSizesReadsEveryPageOfTheBucket() {
        when(amazonS3.doesBucketExistV2("test-bucket")).thenReturn(true);
        ListObjectsV2Result first = new ListObjectsV2Result();
        first.getObjectSummaries().add(summary("a.jpg", 300));
        first.setTruncated(true);
        first.setNextContinuationToken("page-2");
        ListObjectsV2Result second = new ListObjectsV2Result();
        second.getObjectSummaries().add(summary("b.wav", 500));
        when(amazonS3.listObjectsV2(any(ListObjectsV2Request.class))).thenAnswer(invocation ->
                invocation.<ListObjectsV2Request>getArgument(0).getContinuationToken() == null
                        ? first : second);

        assertEquals(java.util.Map.of("a.jpg", 300L, "b.wav", 500L), minioService.fileSizes());
    }

    private static S3ObjectSummary summary(String key, long size) {
        S3ObjectSummary summary = new S3ObjectSummary();
        summary.setKey(key);
        summary.setSize(size);
        return summary;
    }

    @Test
    public void testUploadFileWithStableKey() throws Exception {
        when(multipartFile.getInputStream()).thenReturn(new ByteArrayInputStream("test data".getBytes()));
        when(multipartFile.getOriginalFilename()).thenReturn("test.jpg");
        when(multipartFile.getContentType()).thenReturn("image/jpeg");
        when(multipartFile.getSize()).thenReturn(9L);
        when(amazonS3.doesBucketExistV2("test-bucket")).thenReturn(true);

        String key = minioService.uploadFile(multipartFile, "event-id-image");

        assertEquals("event-id-image.jpg", key);
        verify(amazonS3).putObject(eq("test-bucket"), eq("event-id-image.jpg"),
                any(InputStream.class), any());
    }
}
