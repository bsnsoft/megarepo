package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.StoredBlob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.Map;

/**
 * Content that has been received and written to the blob store, and that no asset refers to yet.
 *
 * <p>Closing it deletes the blob, unless an asset has been recorded with it. To be used in a
 * try-with-resources, so that a refused or failed upload leaves nothing behind.
 */
public final class StagedBlob implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(StagedBlob.class);

    private enum State {
        /** No asset refers to the blob. */
        UNUSED,
        /** An asset refers to it in a transaction that is being committed. */
        COMMITTING,
        RECORDED
    }

    private final BlobStore blobStore;
    private final BlobDeletions deletions;
    private final StoredBlob blob;
    private State state = State.UNUSED;

    StagedBlob(BlobStore blobStore, BlobDeletions deletions, StoredBlob blob) {
        this.blobStore = blobStore;
        this.deletions = deletions;
        this.blob = blob;
    }

    /** The content, from the beginning. Can be opened any number of times. */
    public InputStream open() {
        return blobStore.get(blob.ref()).map(Blob::inputStream).orElseThrow(() -> new MegaRepoException(
                "Blob store '%s' lost a blob it just stored".formatted(blobStore.getName())));
    }

    /** As it is to be stored in {@code assets.blob_ref}. */
    public String blobRef() {
        return blob.ref().toExternalForm();
    }

    public long size() {
        return blob.properties().size();
    }

    public String contentType() {
        return blob.properties().contentType();
    }

    /** In hexadecimal, by algorithm: {@code md5}, {@code sha1}, {@code sha256}, {@code sha512}. */
    public Map<String, String> checksums() {
        return blob.properties().checksums();
    }

    /**
     * The last thing before a commit.
     *
     * @param used whether the transaction has given the blob to an asset. If so, the blob may be in
     *     use from now on, whatever happens
     */
    void committing(boolean used) {
        state = used ? State.COMMITTING : State.UNUSED;
    }

    /** The commit has succeeded. */
    void committed() {
        if (state == State.COMMITTING) {
            state = State.RECORDED;
        }
    }

    @Override
    public void close() {
        switch (state) {
            case UNUSED -> {
                try {
                    blobStore.delete(blob.ref());
                } catch (RuntimeException e) {
                    log.warn("Could not remove {} after its upload failed: {}", blob.ref(), e.getMessage());
                }
            }
            case COMMITTING -> {
                // The connection broke while the database was committing. Nobody knows whether it
                // did, and if it did, deleting the blob now would take the content of an artifact.
                deletions.markUncertain(blobRef(), size());
            }
            case RECORDED -> {
                // An asset has it.
            }
        }
    }
}
