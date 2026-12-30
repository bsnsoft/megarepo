package de.bsnsoft.megarepo.storage.file;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Turns the path in the configuration of a file blob store into a place on disk.
 *
 * <p>Relative paths belong to the data directory ({@code megarepo.data-directory}). A
 * leading {@code data/} stands for the data directory itself, because that is how the
 * paths of the default blob stores are written in every database:
 * {@code data/blobs/maven-releases} is {@code <data-directory>/blobs/maven-releases}.
 *
 * <p>Versions before 0.11.0 took relative paths from the working directory and ignored
 * the setting. With the default setting, and in the Docker image, both are the same
 * place. Where they are not, {@link #locate} finds the files where they are, so that an
 * installation keeps its artifacts whatever the setting says.
 */
public class BlobStoreDirectories {

    private static final Path DATA = Path.of("data");
    private static final String CONTENT = "content";

    private final Path workingDirectory;
    private final Path dataDirectory;

    public BlobStoreDirectories(String dataDirectory) {
        this(dataDirectory, Path.of(""));
    }

    public BlobStoreDirectories(String dataDirectory, Path workingDirectory) {
        this.workingDirectory = workingDirectory.toAbsolutePath().normalize();
        this.dataDirectory = this.workingDirectory.resolve(dataDirectory).normalize();
    }

    /** The absolute path of {@code megarepo.data-directory}. */
    public Path dataDirectory() {
        return dataDirectory;
    }

    /** Where MegaRepo was started, as an absolute path. */
    public Path workingDirectory() {
        return workingDirectory;
    }

    /** Where a blob store with this configuration belongs, and where a new one is created. */
    public Path expected(String configuredPath) {
        Path path = Path.of(configuredPath).normalize();
        if (path.isAbsolute()) {
            return path;
        }
        if (path.equals(DATA)) {
            return dataDirectory;
        }
        return dataDirectory.resolve(path.startsWith(DATA) ? DATA.relativize(path) : path).normalize();
    }

    /**
     * Where an existing blob store is.
     *
     * @param newestBlobIds ids of blobs this store must have, newest first. Only asked for
     *     when there are files in both places.
     */
    public Location locate(String configuredPath, Supplier<List<String>> newestBlobIds) {
        Path expected = expected(configuredPath);
        Path former = workingDirectory.resolve(configuredPath).normalize();
        if (sameDirectory(expected, former) || !Files.isDirectory(former.resolve(CONTENT))) {
            return new Location(expected, expected);
        }
        boolean blobsInExpected = hasBlobs(expected);
        if (!hasBlobs(former)) {
            // Set up there but never used. It stays, unless the expected place is in use:
            // an administrator may have mounted a volume at exactly this path.
            boolean moved = blobsInExpected || Files.isDirectory(expected.resolve(CONTENT));
            return new Location(moved ? expected : former, expected);
        }
        if (!blobsInExpected) {
            return new Location(former, expected);
        }
        List<String> blobIds = newestBlobIds.get();
        return new Location(count(blobIds, former) > count(blobIds, expected) ? former : expected, expected);
    }

    /** Whether there is at least one blob below the directory of a blob store. */
    public static boolean hasBlobs(Path directory) {
        Path content = directory.resolve(CONTENT);
        if (!Files.isDirectory(content)) {
            return false;
        }
        try (Stream<Path> files = Files.walk(content)) {
            return files.anyMatch(file -> file.toString().endsWith(".bytes"));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read blob store directory " + directory, e);
        }
    }

    private static long count(List<String> blobIds, Path directory) {
        Path content = directory.resolve(CONTENT);
        return blobIds.stream().filter(id -> Files.exists(content.resolve(id + ".bytes"))).count();
    }

    private static boolean sameDirectory(Path one, Path other) {
        try {
            return one.equals(other) || (Files.exists(one) && Files.exists(other) && Files.isSameFile(one, other));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * @param path     where the files are
     * @param expected where they would be according to the configuration
     */
    public record Location(Path path, Path expected) {

        public boolean isElsewhere() {
            return !path.equals(expected);
        }
    }
}
