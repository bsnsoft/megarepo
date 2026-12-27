package de.bsnsoft.megarepo.core.storage;

import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Keeps the content of assets. A blob never changes: new content gets a new blob.
 *
 * <p>Formats do not use this directly. The asset store of the repository module does, which keeps
 * blobs and the rows that refer to them in step.
 */
public interface BlobStore {

    String getName();

    BlobStoreType getType();

    void init(Map<String, Object> config);

    /**
     * Writes a blob. When this returns, the blob is complete and survives a crash of the machine;
     * if it throws, there is no blob.
     */
    StoredBlob write(BlobContent content, String contentType);

    /** {@link #write} for those who only need the reference. */
    default BlobRef store(InputStream data, Map<String, String> headers) {
        return write(BlobContent.of(data), headers.getOrDefault("Content-Type", "application/octet-stream")).ref();
    }

    default BlobRef store(InputStream data, long size, Map<String, String> headers) {
        return store(data, headers);
    }

    Optional<Blob> get(BlobRef ref);

    boolean exists(BlobRef ref);

    /** @return whether there was such a blob */
    boolean delete(BlobRef ref);

    default void compact() {}

    /** Empty if the store has no such limit, or does not know it. */
    Optional<Long> availableSpace();

    /**
     * Goes through all files of the store, in no particular order. Files that are written or
     * deleted meanwhile may be left out.
     */
    void visit(BlobStoreVisitor visitor);

    /**
     * Leaves a note in the store that this installation uses it.
     *
     * @return the ids of all installations that have left one. If there are others, this
     *     installation does not know which of the blobs are theirs
     */
    Set<String> register(String installationId);
}
