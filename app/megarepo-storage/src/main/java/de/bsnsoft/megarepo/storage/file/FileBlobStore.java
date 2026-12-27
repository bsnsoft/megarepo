package de.bsnsoft.megarepo.storage.file;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.module.paramnames.ParameterNamesModule;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.StoredBlob;
import de.bsnsoft.megarepo.storage.MultiDigestOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Blobs as files:
 * <pre>
 * content/vol-12/chap-345/{uuid}.bytes       the content
 * content/vol-12/chap-345/{uuid}.properties  size, checksums, content type
 * content/vol-12/chap-345/{uuid}.bytes.tmp   while it is being written
 * installations/{uuid}                       see {@link #register}
 * </pre>
 *
 * <p>The {@code .bytes} file is the blob. It gets its name last, when everything is on the disk, so
 * a blob that is there is complete, however the process or the machine ended.
 */
public class FileBlobStore implements BlobStore {

    private static final Logger log = LoggerFactory.getLogger(FileBlobStore.class);

    static final String BYTES = ".bytes";
    static final String PROPERTIES = ".properties";
    static final String TEMPORARY = ".bytes.tmp";
    private static final String INSTALLATIONS = "installations";

    private static final int BUFFER_SIZE = 64 * 1024;

    private final String name;
    private final ObjectMapper objectMapper;

    private FileBlobStoreConfig config;
    private Path contentDir;
    private VolumeChapterAllocator allocator;
    private volatile DirectorySync chapter;

    public FileBlobStore(String name) {
        this.name = name;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
        this.objectMapper.registerModule(new ParameterNamesModule());
        this.objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public BlobStoreType getType() {
        return BlobStoreType.FILE;
    }

    /** Where the files are. */
    public Path directory() {
        return config.basePath();
    }

    @Override
    public void init(Map<String, Object> config) {
        this.config = FileBlobStoreConfig.fromMap(config);
        this.contentDir = this.config.basePath().resolve("content");
        this.allocator = new VolumeChapterAllocator(contentDir);
        try {
            Files.createDirectories(contentDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to initialize file blob store", e);
        }
    }

    @Override
    public StoredBlob write(BlobContent content, String contentType) {
        String uuid = UUID.randomUUID().toString();
        Path directory = allocator.allocate();
        Path bytesFile = directory.resolve(uuid + BYTES);
        Path temporaryFile = directory.resolve(uuid + TEMPORARY);
        Path propertiesFile = directory.resolve(uuid + PROPERTIES);
        boolean stored = false;
        try {
            DirectorySync names = open(directory);
            BlobProperties properties = writeContent(temporaryFile, content, contentType);
            writeDurably(propertiesFile, objectMapper.writeValueAsBytes(properties));
            Files.move(temporaryFile, bytesFile, StandardCopyOption.ATOMIC_MOVE);
            names.await();
            stored = true;
            String blobId = contentDir.relativize(directory).resolve(uuid).toString();
            return new StoredBlob(new BlobRef(name, blobId), properties);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store blob", e);
        } finally {
            if (!stored) {
                removeRemains(bytesFile, temporaryFile, propertiesFile);
            }
        }
    }

    private static BlobProperties writeContent(Path file, BlobContent content, String contentType)
            throws IOException {
        try (var out = new FileOutputStream(file.toFile());
                var digests = new MultiDigestOutputStream(out);
                var buffered = new BufferedOutputStream(digests, BUFFER_SIZE)) {
            content.writeTo(buffered);
            buffered.flush();
            out.getFD().sync();
            return new BlobProperties(digests.size(), contentType, digests.checksums(), Instant.now(),
                    Map.of("Content-Type", contentType));
        }
    }

    private static void writeDurably(Path file, byte[] content) throws IOException {
        try (var out = new FileOutputStream(file.toFile())) {
            out.write(content);
            out.getFD().sync();
        }
    }

    /**
     * A new directory is lost in a crash as well, unless the one above it is written to the disk.
     * Nobody uses it before that has happened, even if somebody else has created it.
     */
    private DirectorySync open(Path directory) throws IOException {
        DirectorySync open = chapter;
        if (isOpen(open, directory)) {
            return open;
        }
        synchronized (this) {
            if (!isOpen(chapter, directory)) {
                Files.createDirectories(directory);
                DirectorySync.sync(directory.getParent());
                DirectorySync.sync(contentDir);
                chapter = new DirectorySync(directory);
            }
            return chapter;
        }
    }

    private static boolean isOpen(DirectorySync chapter, Path directory) {
        return chapter != null && chapter.directory().equals(directory) && Files.isDirectory(directory);
    }

    /**
     * A transfer that broke off must not leave its bytes behind. If the process dies before it gets
     * here, {@link #visit} finds them.
     */
    private static void removeRemains(Path... files) {
        for (Path file : files) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                log.warn("Could not remove {} after a failed store: {}", file, e.getMessage());
            }
        }
    }

    @Override
    public Optional<Blob> get(BlobRef ref) {
        Path bytesFile = resolve(ref, BYTES);
        Path propertiesFile = resolve(ref, PROPERTIES);
        if (bytesFile == null || !Files.exists(bytesFile)) {
            return Optional.empty();
        }

        try {
            BlobProperties properties = objectMapper.readValue(propertiesFile.toFile(), BlobProperties.class);
            InputStream inputStream = new BufferedInputStream(new FileInputStream(bytesFile.toFile()));
            return Optional.of(new Blob(ref, inputStream, properties));
        } catch (FileNotFoundException e) {
            if (Files.exists(bytesFile)) {
                // There, but unreadable (permissions, lost properties file). That is a
                // fault to report, not a blob that does not exist.
                throw new UncheckedIOException("Failed to read blob", e);
            }
            return Optional.empty(); // deleted since the check above
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read blob", e);
        }
    }

    @Override
    public boolean exists(BlobRef ref) {
        Path bytesFile = resolve(ref, BYTES);
        return bytesFile != null && Files.exists(bytesFile);
    }

    @Override
    public boolean delete(BlobRef ref) {
        Path bytesFile = resolve(ref, BYTES);
        if (bytesFile == null) {
            return false;
        }
        try {
            if (!Files.isDirectory(contentDir)) {
                throw new FileNotFoundException(contentDir + " is not there");
            }
            boolean existed = Files.deleteIfExists(bytesFile);
            // Also if the content is gone already: an earlier attempt may have ended in between.
            Files.deleteIfExists(resolve(ref, PROPERTIES));
            return existed;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to delete blob", e);
        }
    }

    /** @return {@code null} if the id leads out of the content directory */
    private Path resolve(BlobRef ref, String suffix) {
        Path file = contentDir.resolve(ref.blobId() + suffix).normalize();
        return file.startsWith(contentDir) ? file : null;
    }

    @Override
    public Optional<Long> availableSpace() {
        try {
            return Optional.of(Files.getFileStore(config.basePath()).getUsableSpace());
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    @Override
    public void visit(BlobStoreVisitor visitor) {
        try {
            // Volumes on another disk are linked in.
            Files.walkFileTree(contentDir, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                    new ContentWalk(contentDir, visitor));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read blob store '" + name + "': " + e.getMessage(), e);
        }
    }

    @Override
    public Set<String> register(String installationId) {
        Path directory = config.basePath().resolve(INSTALLATIONS);
        try {
            Files.createDirectories(directory);
            try {
                Files.createFile(directory.resolve(installationId));
            } catch (FileAlreadyExistsException e) {
                // From an earlier time.
            }
            try (Stream<Path> notes = Files.list(directory)) {
                return notes.map(note -> note.getFileName().toString()).collect(Collectors.toSet());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write to blob store '" + name + "': " + e, e);
        }
    }
}
