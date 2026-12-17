package com.smartdoorbell.gateway.service;

import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.ListObjectsV2Request;
import com.amazonaws.services.s3.model.ListObjectsV2Result;
import com.amazonaws.services.s3.model.ObjectMetadata;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class MinioService {

    private final AmazonS3 amazonS3;

    @Value("${minio.bucket.name}")
    private String bucketName;

    public MinioService(AmazonS3 amazonS3) {
        this.amazonS3 = amazonS3;
    }

    public void setBucketName(String bucketName) {
        this.bucketName = bucketName;
    }

    public String uploadFile(MultipartFile file) throws IOException {
        return uploadFile(file, null);
    }

    public String uploadFile(MultipartFile file, String stableBaseKey) throws IOException {
        if (!amazonS3.doesBucketExistV2(bucketName)) {
            amazonS3.createBucket(bucketName);
        }

        String originalFilename = file.getOriginalFilename();
        String extension = originalFilename != null && originalFilename.contains(".") ? originalFilename.substring(originalFilename.lastIndexOf(".")) : "";
        String key = (stableBaseKey == null || stableBaseKey.isBlank()
                ? UUID.randomUUID().toString() : stableBaseKey) + extension;

        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentType(file.getContentType());
        metadata.setContentLength(file.getSize());

        amazonS3.putObject(bucketName, key, file.getInputStream(), metadata);

        return key;
    }

    /** Stores bytes under an exact key, replacing any object already there. */
    public void uploadBytes(String key, byte[] data, String contentType) {
        if (!amazonS3.doesBucketExistV2(bucketName)) {
            amazonS3.createBucket(bucketName);
        }
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentType(contentType);
        metadata.setContentLength(data.length);
        amazonS3.putObject(bucketName, key, new java.io.ByteArrayInputStream(data), metadata);
    }

    /** The object's bytes, or null when it does not exist or cannot be read. */
    public byte[] readBytes(String key) {
        com.amazonaws.services.s3.model.S3Object object = getFile(key);
        if (object == null) return null;
        try (object; java.io.InputStream content = object.getObjectContent()) {
            return content.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    public String getPresignedUrl(String key) {
        if (key == null || key.isEmpty()) return null;
        java.util.Date expiration = new java.util.Date();
        long expTimeMillis = expiration.getTime();
        expTimeMillis += 1000 * 60 * 60; // 1 hour expiration
        expiration.setTime(expTimeMillis);
        
        com.amazonaws.services.s3.model.GeneratePresignedUrlRequest generatePresignedUrlRequest = 
                new com.amazonaws.services.s3.model.GeneratePresignedUrlRequest(bucketName, key)
                .withMethod(com.amazonaws.HttpMethod.GET)
                .withExpiration(expiration);
        return amazonS3.generatePresignedUrl(generatePresignedUrlRequest).toString();
    }

    public com.amazonaws.services.s3.model.S3Object getFile(String key) {
        if (key == null || key.isEmpty()) return null;
        try {
            return amazonS3.getObject(bucketName, key);
        } catch (Exception e) {
            return null;
        }
    }

    /** False when storage refused; deleting a file that is already gone succeeds. */
    public boolean deleteFile(String key) {
        if (key == null || key.isEmpty()) return true;
        try {
            amazonS3.deleteObject(bucketName, key);
            return true;
        } catch (Exception e) {
            System.err.println("Failed to delete file from MinIO: " + e.getMessage());
            return false;
        }
    }

    /** The size in bytes of every stored file, by key. Throws when storage cannot be read. */
    public Map<String, Long> fileSizes() {
        Map<String, Long> sizes = new HashMap<>();
        if (!amazonS3.doesBucketExistV2(bucketName)) return sizes;
        ListObjectsV2Request request = new ListObjectsV2Request().withBucketName(bucketName);
        ListObjectsV2Result page;
        do {
            page = amazonS3.listObjectsV2(request);
            page.getObjectSummaries().forEach(file -> sizes.put(file.getKey(), file.getSize()));
            request.setContinuationToken(page.getNextContinuationToken());
        } while (page.isTruncated());
        return sizes;
    }

    public boolean isAvailable() {
        try {
            amazonS3.listBuckets();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
