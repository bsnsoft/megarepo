package de.bsnsoft.megarepo.core.storage;

import java.time.Instant;

/** Is told about every file in a blob store, see {@link BlobStore#visit}. */
public interface BlobStoreVisitor {

    void blob(String blobId, long size, Instant writtenAt);

    /**
     * Part of a blob that never became one, because writing it broke off. No asset can refer to
     * it.
     *
     * @return whether to delete it. A file that has just been written may belong to a transfer
     *     that is still running
     */
    boolean remains(String name, long size, Instant writtenAt);

    /** Nothing this blob store has written. */
    void foreign(String name, long size);
}
