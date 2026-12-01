package com.smartdoorbell.gateway.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads the firmware release that scripts/build-pi-production.sh --firmware-only
 * publishes: a signed image plus manifest.json naming it. The gateway only
 * hosts the file. The doorbell checks the image's RSA signature itself, so
 * nothing here is trusted for authenticity, only for availability.
 */
@Service
public class FirmwareReleaseService {
    static final String MANIFEST_FILE = "manifest.json";
    private static final Logger logger = LoggerFactory.getLogger(FirmwareReleaseService.class);
    private static final Pattern IMAGE_NAME = Pattern.compile("smart-doorbell-[0-9]{1,9}\\.bin");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final Path directory;
    private final ObjectMapper objectMapper;

    public FirmwareReleaseService(@Value("${firmware.dir}") String directory,
                                  ObjectMapper objectMapper) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.objectMapper = objectMapper;
    }

    public record Release(int version, long size, String sha256, String commit,
                          String builtAt, Path image) {}

    /** The published release, or empty if none is published or it is incomplete. */
    public Optional<Release> current() {
        Path manifest = directory.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifest)) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(manifest.toFile());
            JsonNode versionNode = node.path("version");
            JsonNode sizeNode = node.path("size");
            String file = node.path("file").asText("");
            String sha256 = node.path("sha256").asText("");
            if (!versionNode.isInt() || versionNode.asInt() <= 0
                    || !sizeNode.canConvertToLong() || sizeNode.asLong() <= 0
                    || !IMAGE_NAME.matcher(file).matches()
                    || !SHA256.matcher(sha256).matches()) {
                logger.warn("Ignoring malformed firmware manifest {}", manifest);
                return Optional.empty();
            }
            Path image = directory.resolve(file).normalize();
            if (!image.getParent().equals(directory) || !Files.isRegularFile(image)
                    || Files.size(image) != sizeNode.asLong()) {
                logger.warn("Firmware manifest {} names {} but that file is missing or the wrong size",
                        manifest, file);
                return Optional.empty();
            }
            return Optional.of(new Release(versionNode.asInt(), sizeNode.asLong(),
                    sha256, textOrNull(node, "commit"), textOrNull(node, "builtAt"),
                    image));
        } catch (IOException e) {
            logger.warn("Could not read firmware manifest {}: {}", manifest, e.getMessage());
            return Optional.empty();
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || !value.isTextual() ? null : value.asText();
    }
}
