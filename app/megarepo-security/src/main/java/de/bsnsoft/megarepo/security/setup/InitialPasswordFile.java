package de.bsnsoft.megarepo.security.setup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * {@code <data-directory>/admin.password}: where a generated initial password waits for
 * the administrator, as in Sonatype Nexus. Readable by the owner only.
 */
final class InitialPasswordFile {

    private static final Logger log = LoggerFactory.getLogger(InitialPasswordFile.class);

    static final String FILE_NAME = "admin.password";

    private final Path path;

    InitialPasswordFile(Path dataDirectory) {
        this.path = dataDirectory.resolve(FILE_NAME).toAbsolutePath().normalize();
    }

    Path path() {
        return path;
    }

    /**
     * Writes the password, replacing an older file. The content goes to a temporary
     * file that is created with its final permissions, so the password is at no point
     * readable by others and the file is never half written.
     */
    void write(String password) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), FILE_NAME, ".tmp", ownerOnly());
        try {
            Files.writeString(temporary, password + System.lineSeparator());
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Whether the file exists here and holds the password behind {@code passwordHash}. */
    boolean holdsPasswordOf(String passwordHash, PasswordEncoder encoder) {
        try {
            return Files.isRegularFile(path) && encoder.matches(Files.readString(path).strip(), passwordHash);
        } catch (IOException e) {
            log.warn("Cannot read {}: {}", path, e.toString());
            return false;
        }
    }

    /** Removes the file if it is there. A failure is reported, not thrown: the password change itself stands. */
    void delete() {
        try {
            if (Files.deleteIfExists(path)) {
                log.info("Deleted {}, the password in it is no longer valid", path);
            }
        } catch (IOException e) {
            log.warn("Could not delete {}. The password in it is no longer valid; please delete the file: {}",
                    path, e.toString());
        }
    }

    private static FileAttribute<?>[] ownerOnly() {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return new FileAttribute<?>[0];
        }
        return new FileAttribute<?>[] {
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        };
    }
}
