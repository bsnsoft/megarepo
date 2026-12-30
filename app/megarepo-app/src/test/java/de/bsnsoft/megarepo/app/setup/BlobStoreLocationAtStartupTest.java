package de.bsnsoft.megarepo.app.setup;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionOperations;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What an installation finds after the upgrade in which {@code megarepo.data-directory}
 * starts to apply: its artifacts, wherever they were written before.
 */
@ExtendWith(OutputCaptureExtension.class)
class BlobStoreLocationAtStartupTest {

    private static final Map<String, Object> CONFIG = Map.of("path", "data/blobs/default");

    @TempDir
    Path root;

    private final MockEnvironment environment = new MockEnvironment();
    private final AssetJpaRepository assets = mock(AssetJpaRepository.class);
    private BlobRef stored;

    /** A version before 0.11.0 has stored something: below the working directory, whatever the settings said. */
    @BeforeEach
    void storeWithAnOldVersion() {
        stored = new BlobStoreManager(new BlobStoreDirectories("data", root.resolve("opt")))
                .create("default", BlobStoreType.FILE, CONFIG)
                .store(new ByteArrayInputStream("artifact".getBytes()), Map.of());
        when(assets.findNewestBlobRefs(eq("default"), any())).thenReturn(List.of(stored.toExternalForm()));
    }

    @Test
    @DisplayName("Docker image: the settings name the place where the files are, no warning")
    void sameDirectory(CapturedOutput output) {
        environment.setProperty("megarepo.blob-stores.default-path", root.resolve("opt/data/blobs/default").toString());

        BlobStoreManager manager = start(root.resolve("opt/data").toString());

        assertThat(manager.get("default").exists(stored)).isTrue();
        assertThat(output)
                .contains("directory=" + root.resolve("opt/data/blobs/default"))
                .doesNotContain("] WARN ");
    }

    @Test
    @DisplayName("both settings name other places: the files are found, and the log says where")
    void otherDirectory(CapturedOutput output) {
        environment.setProperty("megarepo.blob-stores.default-path", "/mnt/never-used");

        BlobStoreManager manager = start(root.resolve("srv").toString());

        assertThat(manager.get("default").exists(stored)).isTrue();
        assertThat(manager.directory("default")).contains(root.resolve("opt/data/blobs/default"));
        assertThat(root.resolve("srv")).as("the health check wants it to exist").isDirectory();
        assertThat(output)
                .contains("1 blob store(s) are not in the data directory " + root.resolve("srv"))
                .contains("default: %s instead of %s".formatted(
                        root.resolve("opt/data/blobs/default"), root.resolve("srv/blobs/default")))
                .contains("megarepo.blob-stores.default-path is set to /mnt/never-used, but has no effect");
    }

    @Test
    @DisplayName("the files are nowhere: said once at startup, not by a 404 for each download")
    void filesMissing(CapturedOutput output) {
        start(root.resolve("elsewhere/data").toString(), root.resolve("elsewhere"));

        assertThat(output)
                .contains("Blob store 'default' is empty, but the database lists artifacts in it")
                .contains(root.resolve("elsewhere/data/blobs/default").toString());
    }

    private BlobStoreManager start(String dataDirectory) {
        return start(dataDirectory, root.resolve("opt"));
    }

    private BlobStoreManager start(String dataDirectory, Path workingDirectory) {
        BlobStoreDirectories directories = new BlobStoreDirectories(dataDirectory, workingDirectory);
        BlobStoreManager manager = new BlobStoreManager(directories);

        BlobStoreEntity entity = new BlobStoreEntity();
        entity.setName("default");
        entity.setType("file");
        entity.setConfig(CONFIG);
        BlobStoreJpaRepository blobStores = mock(BlobStoreJpaRepository.class);
        when(blobStores.findAll()).thenReturn(List.of(entity));
        RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);
        when(repositories.count()).thenReturn(1L);

        new FirstRunSetup(new BlobStoreSettings(manager, directories, blobStores, assets), manager, directories,
                blobStores, repositories, mock(GroupMemberJpaRepository.class),
                TransactionOperations.withoutTransaction(), mock(JdbcTemplate.class),
                mock(ServletWebServerApplicationContext.class, Mockito.RETURNS_DEEP_STUBS), environment)
                .run(new DefaultApplicationArguments());
        return manager;
    }
}
