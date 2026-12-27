package de.bsnsoft.megarepo.app.health;

import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Reports DOWN when the directory of a file blob store is missing or not writable, and
 * lists where the blob stores are.
 *
 * <p>Only blob stores that a hosted or proxy repository uses count. One that is left over
 * from an attempt to create it, or that belongs to a group and stays empty, is no reason
 * to take the instance out of service.
 */
@Component
public class BlobStoreHealthIndicator extends AbstractHealthIndicator {

    private final BlobStoreManager blobStoreManager;
    private final BlobStoreJpaRepository blobStoreJpaRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;

    public BlobStoreHealthIndicator(
            BlobStoreManager blobStoreManager,
            BlobStoreJpaRepository blobStoreJpaRepository,
            RepositoryJpaRepository repositoryJpaRepository) {
        super("Blob store health check failed");
        this.blobStoreManager = blobStoreManager;
        this.blobStoreJpaRepository = blobStoreJpaRepository;
        this.repositoryJpaRepository = repositoryJpaRepository;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        Set<String> inUse = repositoryJpaRepository.findBlobStoreNamesInUse();

        Map<String, String> stores = new TreeMap<>();
        builder.up();
        for (BlobStoreEntity store : blobStoreJpaRepository.findAll()) {
            if (!"file".equalsIgnoreCase(store.getType())) {
                continue;
            }
            Path directory = blobStoreManager.directory(store.getName()).orElse(null);
            String problem = problemWith(directory);
            stores.put(store.getName(), (directory == null ? store.getConfig().get("path") : directory)
                    + (problem == null ? "" : " (" + problem + ")"));
            if (problem != null && inUse.contains(store.getName())) {
                builder.down();
            }
        }
        builder.withDetail("directories", stores);
    }

    private static String problemWith(Path directory) {
        if (directory == null) {
            return "not initialized, the log says why";
        }
        if (!Files.isDirectory(directory)) {
            return "directory does not exist";
        }
        return Files.isWritable(directory) ? null : "directory is not writable";
    }
}
