package de.bsnsoft.megarepo.storage;

import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories.Location;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a file blob store is, given a data directory and a working directory. Versions
 * before 0.11.0 only looked at the working directory, so the interesting cases are the
 * installations in which the two differ and the files are already somewhere.
 */
class BlobStoreDirectoriesTest {

    private static final String CONFIGURED = "data/blobs/maven-releases";
    private static final Supplier<List<String>> NOT_ASKED = () -> {
        throw new AssertionError("The database is only needed when there are files in both places");
    };

    @TempDir
    Path root;

    private Path workingDirectory;
    private Path former;
    private Path expected;
    private BlobStoreDirectories directories;

    @BeforeEach
    void setUp() {
        workingDirectory = root.resolve("opt");
        former = workingDirectory.resolve(CONFIGURED);
        expected = root.resolve("srv/blobs/maven-releases");
        directories = new BlobStoreDirectories(root.resolve("srv").toString(), workingDirectory);
    }

    @ParameterizedTest(name = "{0} in data directory {1} is {2}")
    @DisplayName("a relative path belongs to the data directory, for which data/ stands")
    @CsvSource({
        "data/blobs/x,   ./data, /opt/data/blobs/x",
        "./data/blobs/x, data,   /opt/data/blobs/x",
        "data/blobs/x,   /srv,   /srv/blobs/x",
        "data,           /srv,   /srv",
        "team,           /srv,   /srv/team",
        "database/x,     /srv,   /srv/database/x",
        "/mnt/blobs,     /srv,   /mnt/blobs",
    })
    void expected(String configured, String dataDirectory, String result) {
        assertThat(new BlobStoreDirectories(dataDirectory, Path.of("/opt")).expected(configured))
                .isEqualTo(Path.of(result));
    }

    @Test
    @DisplayName("nothing on disk yet: the data directory")
    void newInstallation() {
        assertThat(directories.locate(CONFIGURED, NOT_ASKED)).isEqualTo(new Location(expected, expected));
    }

    @Test
    @DisplayName("files only in the working directory: used there, and reported")
    void filesInWorkingDirectory() throws IOException {
        blob(former, "one");
        Files.createDirectories(expected.resolve("content"));

        Location location = directories.locate(CONFIGURED, NOT_ASKED);

        assertThat(location.path()).isEqualTo(former);
        assertThat(location.isElsewhere()).isTrue();
    }

    @Test
    @DisplayName("files moved to the data directory: used there")
    void filesMoved() throws IOException {
        blob(expected, "one");
        Files.createDirectories(former.resolve("content"));

        assertThat(directories.locate(CONFIGURED, NOT_ASKED).path()).isEqualTo(expected);
    }

    @Test
    @DisplayName("set up in the working directory but still empty: stays, a volume may be mounted there")
    void emptyInWorkingDirectory() throws IOException {
        Files.createDirectories(former.resolve("content"));

        assertThat(directories.locate(CONFIGURED, NOT_ASKED).path()).isEqualTo(former);
    }

    @Test
    @DisplayName("files in both places: the one that has what the database lists")
    void filesInBothPlaces() throws IOException {
        blob(former, "old");
        blob(former, "new");
        blob(expected, "old");

        assertThat(directories.locate(CONFIGURED, () -> List.of("new", "old")).path()).isEqualTo(former);

        blob(expected, "new");
        assertThat(directories.locate(CONFIGURED, () -> List.of("new", "old")).path())
                .as("a complete copy is a move")
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("a link to the data directory is the data directory")
    void linkedDirectory() throws IOException {
        blob(expected, "one");
        Files.createDirectories(workingDirectory);
        Files.createSymbolicLink(workingDirectory.resolve("data"), root.resolve("srv"));

        assertThat(directories.locate(CONFIGURED, NOT_ASKED).isElsewhere()).isFalse();
    }

    @Test
    @DisplayName("a new blob store is created in the data directory")
    void managerUsesTheDataDirectory() {
        BlobStoreManager manager = new BlobStoreManager(directories);
        manager.create("maven-releases", BlobStoreType.FILE, Map.of("path", CONFIGURED));

        assertThat(manager.directory("maven-releases")).contains(expected);
        assertThat(expected.resolve("content")).isDirectory();
        assertThat(former).doesNotExist();
        assertThat(manager.directory("unknown")).isEmpty();
    }

    private static void blob(Path store, String id) throws IOException {
        Path content = Files.createDirectories(store.resolve("content"));
        Files.writeString(content.resolve(id + ".bytes"), id);
    }
}
