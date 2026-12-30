package de.bsnsoft.megarepo.storage;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import de.bsnsoft.megarepo.storage.file.FileBlobStore;
import de.bsnsoft.megarepo.storage.s3.S3BlobStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public class BlobStoreManager {

    private final Map<String, BlobStore> stores = new ConcurrentHashMap<>();
    private final BlobStoreDirectories directories;
    private final OutboundNetwork network;
    private final TemporaryFiles temporaryFiles;
    /** Asked for a blob store that is not there yet; {@link #create}s it if there is one of that name. */
    private volatile Consumer<String> loader = name -> {};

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

    /** Another instance may have created a blob store since this one was started. */
    public void loadMissingWith(Consumer<String> loader) {
        this.loader = loader;
    }

    public BlobStore get(String name) {
        BlobStore store = stores.get(name);
        if (store == null) {
            loader.accept(name);
            store = stores.get(name);
        }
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

    /**
     * Tries whether a bucket can be used, by storing, reading and deleting a small object. Otherwise the
     * first upload would be the first to find out.
     *
     * @throws MegaRepoException if not, with the reason
     */
    public void tryS3(Map<String, Object> config) {
        try (S3BlobStore store = new S3BlobStore("test", network, temporaryFiles)) {
            store.init(config);
            BlobRef ref = store.write(BlobContent.of("MegaRepo".getBytes(StandardCharsets.US_ASCII)), "text/plain").ref();
            try (Blob blob = store.get(ref).orElseThrow(() -> new MegaRepoException("The object just stored is not there"))) {
                blob.inputStream().readAllBytes();
            } catch (IOException e) {
                throw new MegaRepoException("S3 error while reading: " + e.getMessage(), e);
            }
            store.delete(ref);
        }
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
