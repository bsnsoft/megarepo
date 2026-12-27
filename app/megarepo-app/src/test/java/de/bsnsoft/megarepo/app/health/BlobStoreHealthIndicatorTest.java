package de.bsnsoft.megarepo.app.health;

import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The check looks at the directories that are in use, not at one named by a setting. */
class BlobStoreHealthIndicatorTest {

    @TempDir
    Path dataDirectory;

    private final BlobStoreJpaRepository blobStores = mock(BlobStoreJpaRepository.class);
    private final RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);
    private final List<BlobStoreEntity> entities = new ArrayList<>();
    private BlobStoreManager manager;
    private BlobStoreHealthIndicator indicator;

    @BeforeEach
    void setUp() {
        manager = new BlobStoreManager(new BlobStoreDirectories(dataDirectory.toString()));
        indicator = new BlobStoreHealthIndicator(manager, blobStores, repositories);
        when(blobStores.findAll()).thenReturn(entities);
        when(repositories.findBlobStoreNamesInUse()).thenReturn(Set.of("releases", "remote"));

        addStore("releases", "File");
        addStore("spare", "file");
        entities.add(entity("remote", "S3"));
    }

    @Test
    @DisplayName("UP, with the directory of every file blob store")
    void up() {
        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("directories", Map.of(
                "releases", dataDirectory.resolve("blobs/releases").toString(),
                "spare", dataDirectory.resolve("blobs/spare").toString()));
    }

    @Test
    @DisplayName("DOWN when the directory of a blob store in use disappears")
    void directoryGone() throws IOException {
        FileSystemUtils.deleteRecursively(dataDirectory.resolve("blobs/releases"));

        assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(indicator.health().getDetails().toString()).contains("blobs/releases (directory does not exist)");
    }

    @Test
    @DisplayName("DOWN when a blob store in use could not be initialized")
    void notInitialized() {
        manager.delete("releases");

        assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN);
    }

    @Test
    @DisplayName("a blob store that no repository uses does not take the instance out of service")
    void unusedBlobStore() throws IOException {
        FileSystemUtils.deleteRecursively(dataDirectory.resolve("blobs/spare"));
        entities.add(entity("failed-attempt", "File"));

        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(indicator.health().getDetails().toString()).contains("directory does not exist", "not initialized");
    }

    private void addStore(String name, String type) {
        BlobStoreEntity entity = entity(name, type);
        entities.add(entity);
        manager.create(name, BlobStoreType.FILE, entity.getConfig());
    }

    private static BlobStoreEntity entity(String name, String type) {
        BlobStoreEntity entity = new BlobStoreEntity();
        entity.setName(name);
        entity.setType(type);
        entity.setConfig(Map.of("path", "data/blobs/" + name));
        return entity;
    }
}
