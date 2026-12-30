package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The layers that are being uploaded. Each upload collects its chunks in a temporary file
 * until the client completes it.
 *
 * <p>An upload nobody has continued for the grace period of the garbage collector is given
 * up. What counts is the last byte received, not the age: a large layer over a slow line can
 * take hours.
 */
@Component
public class DockerUploads {

    private static final Logger log = LoggerFactory.getLogger(DockerUploads.class);

    private final Map<String, Upload> uploads = new ConcurrentHashMap<>();
    private final Duration idleTimeout;
    private final TemporaryFiles temporaryFiles;

    public DockerUploads(DockerProperties properties, TemporaryFiles temporaryFiles) {
        this.idleTimeout = properties.gc().gracePeriod();
        this.temporaryFiles = temporaryFiles;
    }

    Upload start(UUID repositoryId, String image) throws IOException {
        discardIdle();
        String id = UUID.randomUUID().toString();
        var upload = new Upload(id, repositoryId, image, temporaryFiles.create("docker-upload-"));
        uploads.put(id, upload);
        return upload;
    }

    Optional<Upload> find(String id, UUID repositoryId, String image) {
        return Optional.ofNullable(uploads.get(id))
                .filter(upload -> upload.repositoryId.equals(repositoryId) && upload.image.equals(image));
    }

    /** Ends the upload and deletes its file. */
    void discard(Upload upload) {
        uploads.remove(upload.id);
        try {
            Files.deleteIfExists(upload.file);
        } catch (IOException e) {
            log.warn("Failed to delete the temporary file of upload {}: {}", upload.id, e.getMessage());
        }
    }

    void discardIdle() {
        Instant cutoff = Instant.now().minus(idleTimeout);
        for (Upload upload : uploads.values()) {
            if (upload.lastActivity.isBefore(cutoff)) {
                log.info("Giving up Docker upload {} of image {}: no data since {}",
                        upload.id, upload.image, upload.lastActivity);
                discard(upload);
            }
        }
    }

    static final class Upload {

        private final String id;
        private final UUID repositoryId;
        private final String image;
        private final Path file;
        private volatile long length;
        private volatile Instant lastActivity = Instant.now();

        private Upload(String id, UUID repositoryId, String image, Path file) {
            this.id = id;
            this.repositoryId = repositoryId;
            this.image = image;
            this.file = file;
        }

        String id() {
            return id;
        }

        Path file() {
            return file;
        }

        /** What has been received in complete chunks. */
        long length() {
            return length;
        }

        /**
         * Adds a chunk. If the transfer breaks off, the chunk is dropped as a whole, so that the
         * client can send it again.
         *
         * @param start the position the client has in mind for this chunk, if it says so
         * @return {@code false} if that is not the end of what has been received so far
         */
        synchronized boolean append(InputStream chunk, Optional<Long> start) throws IOException {
            if (start.isPresent() && start.get() != length) {
                return false;
            }
            boolean complete = false;
            try (OutputStream out = new FileOutputStream(file.toFile(), true)) {
                byte[] buffer = new byte[8192];
                long received = 0;
                int count;
                while ((count = chunk.read(buffer)) != -1) {
                    out.write(buffer, 0, count);
                    received += count;
                    lastActivity = Instant.now();
                }
                length += received;
                complete = true;
            } finally {
                if (!complete) {
                    try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                        channel.truncate(length);
                    }
                }
            }
            return true;
        }
    }
}
