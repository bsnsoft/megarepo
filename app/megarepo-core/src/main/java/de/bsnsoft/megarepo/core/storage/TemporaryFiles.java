package de.bsnsoft.megarepo.core.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Files that are needed for the time of one request, such as an upload on its way to S3. They can be
 * as large as an artifact.
 *
 * <p>Whoever creates one deletes it. If the process is killed, nobody does, so all of them are in a
 * directory that belongs to this process, and the next one finds it: {@link #removeAbandoned}. Several
 * processes can share the directory for temporary files, so there has to be a way to tell whether
 * the owner is still there. It holds a lock on a file next to its directory, and the operating
 * system releases that however the process ends:
 *
 * <pre>
 * megarepo-{uuid}/      the files
 * megarepo-{uuid}.lock  locked for as long as the process runs
 * </pre>
 */
public final class TemporaryFiles implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(TemporaryFiles.class);

    private static final String LOCK = ".lock";
    private static final Pattern LOCK_FILE = Pattern.compile("megarepo-[0-9a-f-]{36}\\.lock");

    /** Until 0.12.0 they were next to those of all other programs. */
    private static final Pattern OF_EARLIER_VERSIONS =
            Pattern.compile("megarepo-s3-\\d+\\.tmp|docker-upload-[0-9a-f-]{36}-\\d+\\.tmp");

    /** Earlier versions hold no lock, and one of them could be running. No transfer pauses that long. */
    private static final Duration OLD = Duration.ofHours(24);

    /**
     * The locks of this process, which may have several instances in it. It must not even open and
     * close such a file: on POSIX systems that would release the lock.
     */
    private static final Set<Path> OWN = ConcurrentHashMap.newKeySet();

    private final Path parent;
    private final Path directory;
    private final Path lockFile;
    private final FileChannel lock;

    /** What has been deleted. */
    public record Removed(int files, long bytes) {}

    /** In the directory that Java uses for temporary files ({@code java.io.tmpdir}). */
    public TemporaryFiles() {
        this(Path.of(System.getProperty("java.io.tmpdir")));
    }

    public TemporaryFiles(Path parent) {
        this.parent = parent.toAbsolutePath();
        String name = "megarepo-" + UUID.randomUUID();
        this.directory = this.parent.resolve(name);
        this.lockFile = this.parent.resolve(name + LOCK);
        OWN.add(lockFile);
        this.lock = lock();
        try {
            createDirectory();
        } catch (IOException e) {
            log.warn("Cannot create {} for temporary files: {}", directory, e.toString());
        }
    }

    /** Others on this machine have no business in there. */
    private void createDirectory() throws IOException {
        if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        FileAttribute<?>[] attributes = Files.getFileAttributeView(parent, PosixFileAttributeView.class) == null
                ? new FileAttribute<?>[0]
                : new FileAttribute<?>[] {
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
                };
        try {
            Files.createDirectory(directory, attributes);
        } catch (FileAlreadyExistsException e) {
            // Another request was faster.
        }
    }

    private FileChannel lock() {
        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            // Somebody who is looking for abandoned files can have been faster, and has deleted the
            // lock file. That is no problem: without one nobody touches the directory.
            channel.lock();
            return channel;
        } catch (IOException e) {
            log.warn("Cannot lock {}. Temporary files of a process that is killed will stay in {}: {}",
                    lockFile, parent, e.toString());
            closeQuietly(channel);
            return null;
        }
    }

    public Path directory() {
        return directory;
    }

    /** An empty file. Some systems delete what has not changed in /tmp for a while, also the directory. */
    public Path create(String prefix) throws IOException {
        createDirectory();
        return Files.createTempFile(directory, prefix, ".tmp");
    }

    /**
     * Deletes the files of processes that are gone. Those of a process that is running stay, whatever
     * their age.
     */
    public Removed removeAbandoned() {
        var removal = new Removal();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(parent, "{megarepo-,docker-upload-}*")) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (LOCK_FILE.matcher(name).matches()) {
                    removeIfAbandoned(entry, removal);
                } else if (OF_EARLIER_VERSIONS.matcher(name).matches()) {
                    removal.removeOld(entry);
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Cannot look for abandoned temporary files in {}: {}", parent, e.toString());
        }
        if (removal.files > 0) {
            log.info("Deleted {} temporary files that a killed process has left in {}, {} MB",
                    removal.files, parent, Math.round(removal.bytes / 1e6));
        }
        return new Removed(removal.files, removal.bytes);
    }

    private static void removeIfAbandoned(Path lockFile, Removal removal) {
        if (OWN.contains(lockFile)) {
            return;
        }
        try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE); FileLock lock = channel.tryLock()) {
            if (lock == null) {
                return; // Its owner is alive.
            }
            String name = lockFile.getFileName().toString();
            Path directory = lockFile.resolveSibling(name.substring(0, name.length() - LOCK.length()));
            if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                Files.walkFileTree(directory, removal);
            }
            Files.deleteIfExists(lockFile);
        } catch (IOException e) {
            // Of another user, or somebody else has just deleted it.
            log.debug("Leaving {} alone: {}", lockFile, e.toString());
        }
    }

    private static final class Removal extends SimpleFileVisitor<Path> {

        private int files;
        private long bytes;

        void removeOld(Path file) {
            try {
                var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isRegularFile()
                        && attributes.lastModifiedTime().toInstant().isBefore(Instant.now().minus(OLD))) {
                    visitFile(file, attributes);
                }
            } catch (IOException e) {
                log.debug("Leaving {} alone: {}", file, e.toString());
            }
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
            Files.delete(file);
            files++;
            bytes += attributes.size();
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
            Files.delete(directory);
            return FileVisitResult.CONTINUE;
        }
    }

    /** At the end of the application, when no request is running any more. */
    @Override
    public void close() {
        try {
            if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                Files.walkFileTree(directory, new Removal());
            }
            Files.deleteIfExists(lockFile);
        } catch (IOException e) {
            log.warn("Could not delete the temporary files in {}: {}", directory, e.toString());
        }
        closeQuietly(lock);
        OWN.remove(lockFile);
    }

    private static void closeQuietly(FileChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException e) {
                log.debug("Cannot close a lock file: {}", e.toString());
            }
        }
    }
}
