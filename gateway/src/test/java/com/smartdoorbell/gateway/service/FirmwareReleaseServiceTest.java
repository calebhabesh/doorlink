package com.smartdoorbell.gateway.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FirmwareReleaseServiceTest {
    private static final String SHA = "0123456789abcdef".repeat(4);

    @TempDir Path directory;

    private FirmwareReleaseService service() {
        return new FirmwareReleaseService(directory.toString(), new ObjectMapper());
    }

    private void manifest(String json) throws Exception {
        Files.writeString(directory.resolve(FirmwareReleaseService.MANIFEST_FILE), json);
    }

    @Test
    void nothingIsPublishedWithoutAManifest() {
        assertTrue(service().current().isEmpty());
    }

    @Test
    void aCompleteReleaseIsOffered() throws Exception {
        Files.write(directory.resolve("smart-doorbell-7.bin"), new byte[] {1, 2, 3, 4});
        manifest("""
                {"version":7,"file":"smart-doorbell-7.bin","size":4,"sha256":"%s",
                 "commit":"abc123","builtAt":"2026-12-01T18:00:00Z"}""".formatted(SHA));

        FirmwareReleaseService.Release release = service().current().orElseThrow();
        assertEquals(7, release.version());
        assertEquals(4, release.size());
        assertEquals("abc123", release.commit());
        assertEquals(directory.resolve("smart-doorbell-7.bin").toAbsolutePath(),
                release.image().toAbsolutePath());
    }

    @Test
    void aHalfCopiedImageIsNotOffered() throws Exception {
        Files.write(directory.resolve("smart-doorbell-7.bin"), new byte[] {1, 2});
        manifest("""
                {"version":7,"file":"smart-doorbell-7.bin","size":4,"sha256":"%s"}""".formatted(SHA));
        assertTrue(service().current().isEmpty());
    }

    @Test
    void aMissingImageIsNotOffered() throws Exception {
        manifest("""
                {"version":7,"file":"smart-doorbell-7.bin","size":4,"sha256":"%s"}""".formatted(SHA));
        assertTrue(service().current().isEmpty());
    }

    @Test
    void malformedManifestsAreIgnored() throws Exception {
        Files.write(directory.resolve("smart-doorbell-7.bin"), new byte[] {1, 2, 3, 4});
        Path outside = directory.getParent().resolve("smart-doorbell-7.bin");
        String[] manifests = {
                "not json",
                """
                {"version":"7","file":"smart-doorbell-7.bin","size":4,"sha256":"%s"}""",
                """
                {"version":0,"file":"smart-doorbell-7.bin","size":4,"sha256":"%s"}""",
                """
                {"version":7,"file":"../smart-doorbell-7.bin","size":4,"sha256":"%s"}""",
                """
                {"version":7,"file":"%s","size":4,"sha256":"%%s"}""".formatted(outside),
                """
                {"version":7,"file":"smart-doorbell-7.bin","size":4,"sha256":"short"}""",
                """
                {"version":7,"file":"smart-doorbell-7.bin","size":0,"sha256":"%s"}""",
        };
        for (String json : manifests) {
            manifest(json.contains("%s") ? json.formatted(SHA) : json);
            assertTrue(service().current().isEmpty(), json);
        }
    }
}
