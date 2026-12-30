package de.bsnsoft.megarepo.storage;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import de.bsnsoft.megarepo.storage.file.FileBlobStore;
import de.bsnsoft.megarepo.storage.s3.S3BlobStore;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class BlobStoreManager {

    private final Map<String, BlobStore> stores = new ConcurrentHashMap<>();
    private final BlobStoreDirectories directories;
    private final OutboundNetwork network;
    private final TemporaryFiles temporaryFiles;

    /** For stores in directories only. */
    public BlobStoreManager(BlobStoreDirectories directories) {
        this(directories, new OutboundNetwork(), null);
    }

    public BlobStoreManager(
            BlobStoreDirectories directories, OutboundNetwork network, TemporaryFiles temporaryFiles) {
        this.directories = directories;
        this.network = network;
        this.temporaryFiles = temporaryFiles;
    }

    public BlobStore get(String name) {
        BlobStore store = stores.get(name);
        if (store == null) {
            throw new IllegalArgumentException("Blob store not found: " + name);
        }
        return store;
    }

    public BlobStore create(String name, BlobStoreType type, Map<String, Object> config) {
        BlobStore store = switch (type) {
            case FILE -> new FileBlobStore(name);
            case S3 -> new S3BlobStore(name, network, temporaryFiles);
        };
        if (type == BlobStoreType.FILE) {
            config = new HashMap<>(config);
            config.put("path", directories.expected((String) config.get("path")).toString());
        }
        store.init(config);
        stores.put(name, store);
        return store;
    }

    /** Where the files of a blob store are; empty if it is not on disk or not initialized. */
    public Optional<Path> directory(String name) {
        return stores.get(name) instanceof FileBlobStore store ? Optional.of(store.directory()) : Optional.empty();
    }

    public void delete(String name) {
        stores.remove(name);
    }

    /** All blob stores that are initialized, by name. */
    public List<BlobStore> list() {
        return stores.values().stream().sorted(Comparator.comparing(BlobStore::getName)).toList();
    }
}
