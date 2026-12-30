package de.bsnsoft.megarepo.app.setup;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories.Location;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the blob stores this instance works with in step with the database. Another instance may have
 * created or deleted one.
 */
@Component
public class BlobStoreSettings {

    private static final Logger log = LoggerFactory.getLogger(BlobStoreSettings.class);

    /** Enough to tell a directory in use from an old copy of it. */
    private static final int BLOBS_TO_LOOK_FOR = 200;

    private final BlobStoreManager blobStores;
    private final BlobStoreDirectories directories;
    private final BlobStoreJpaRepository settings;
    private final AssetJpaRepository assets;

    /** As they are stored, by name. One that was created here a moment ago may be missing. */
    private final Map<String, Map<String, Object>> loaded = new ConcurrentHashMap<>();

    /** Why one could not be used, by name. It is tried again and again, and said once. */
    private final Map<String, String> failures = new ConcurrentHashMap<>();

    public BlobStoreSettings(
            BlobStoreManager blobStores,
            BlobStoreDirectories directories,
            BlobStoreJpaRepository settings,
            AssetJpaRepository assets) {
        this.blobStores = blobStores;
        this.directories = directories;
        this.settings = settings;
        this.assets = assets;
        blobStores.loadMissingWith(name -> settings.findById(name).ifPresent(this::load));
    }

    /** @return where the files are of those that are not in the data directory */
    List<String> loadAll() {
        List<String> elsewhere = new ArrayList<>();
        for (BlobStoreEntity entity : settings.findAll()) {
            Location location = load(entity);
            if (location != null && location.isElsewhere()) {
                elsewhere.add("%n  %s: %s instead of %s"
                        .formatted(entity.getName(), location.path(), location.expected()));
            }
        }
        return elsewhere;
    }

    /** Applies what another instance has changed. The settings of a blob store change if it is created again. */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void refresh() {
        Set<String> gone = new HashSet<>(loaded.keySet());
        for (BlobStoreEntity entity : settings.findAll()) {
            gone.remove(entity.getName());
            if (!entity.getConfig().equals(loaded.get(entity.getName()))) {
                load(entity);
            }
        }
        for (String name : gone) {
            log.info("Blob store '{}' has been deleted by another instance", name);
            loaded.remove(name);
            blobStores.delete(name);
        }
    }

    /** @return where its files are, {@code null} if they are in no directory or it cannot be used */
    private synchronized Location load(BlobStoreEntity entity) {
        String name = entity.getName();
        try {
            BlobStoreType type = BlobStoreType.valueOf(entity.getType().toUpperCase());
            Map<String, Object> config = new HashMap<>(entity.getConfig());
            Location location = null;
            if (type == BlobStoreType.FILE) {
                location = directories.locate(
                        (String) config.get("path"), () -> newestBlobIds(name, BLOBS_TO_LOOK_FOR));
                config.put("path", location.path().toString());
            }
            blobStores.create(name, type, config);
            loaded.put(name, entity.getConfig());
            failures.remove(name);
            log.info("Initialized blob store '{}' (type={}{})", name, entity.getType(),
                    blobStores.directory(name).map(directory -> ", directory=" + directory).orElse(""));
            warnIfFilesAreMissing(name);
            return location;
        } catch (Exception e) {
            if (!e.toString().equals(failures.put(name, e.toString()))) {
                log.error("Failed to initialize blob store '{}': {}", name, e.getMessage(), e);
            }
            return null;
        }
    }

    /** The usual reasons are another working directory, or a restored database without its files. */
    private void warnIfFilesAreMissing(String blobStore) {
        blobStores.directory(blobStore)
                .filter(directory -> !BlobStoreDirectories.hasBlobs(directory))
                .filter(directory -> !newestBlobIds(blobStore, 1).isEmpty())
                .ifPresent(directory -> log.warn(
                        "Blob store '{}' is empty, but the database lists artifacts in it, which cannot be "
                                + "downloaded. Expected the files in {}. Check megarepo.data-directory and the "
                                + "volume mounted there.",
                        blobStore, directory));
    }

    private List<String> newestBlobIds(String blobStore, int limit) {
        return assets.findNewestBlobRefs(blobStore, Limit.of(limit)).stream()
                .map(BlobRef::parse)
                .filter(ref -> ref.blobStoreName().equals(blobStore))
                .map(BlobRef::blobId)
                .toList();
    }
}
