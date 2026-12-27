package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deletes blobs, but only those no asset uses any more.
 *
 * <p>Several assets can share one blob: a Docker push that finds a layer in another image
 * mounts it, which adds a row pointing to the same blob. Deleting the blob together with
 * the first of these rows breaks the others.
 *
 * <p>An asset that starts to share the blob between the check and the deletion is not
 * noticed. Whoever adds an asset for an existing blob therefore holds a lock on one that has
 * it already, until the new one is committed. A deletion waits for that lock, and the check
 * after it finds the new asset. The Docker format does so.
 */
@Component
public class UnreferencedBlobs {

    private static final Logger log = LoggerFactory.getLogger(UnreferencedBlobs.class);

    private final AssetJpaRepository assetJpaRepository;
    private final BlobStoreManager blobStoreManager;

    public UnreferencedBlobs(AssetJpaRepository assetJpaRepository, BlobStoreManager blobStoreManager) {
        this.assetJpaRepository = assetJpaRepository;
        this.blobStoreManager = blobStoreManager;
    }

    /**
     * Deletes the blob unless an asset still refers to it.
     *
     * <p>Call this <b>after</b> the transaction that deleted or changed the asset has been
     * committed. Before that, the row is still there for everybody else, and if the commit
     * fails it stays, without its content.
     *
     * <p>A failure is logged and not thrown: the asset is gone either way, and what is left
     * behind is a file nobody uses.
     *
     * @param blobRef the reference as stored in {@code assets.blob_ref}, may be {@code null}
     * @return whether the blob was deleted
     */
    public boolean delete(String blobRef) {
        if (blobRef == null || assetJpaRepository.existsByBlobRef(blobRef)) {
            return false;
        }
        try {
            var ref = BlobRef.parse(blobRef);
            return blobStoreManager.get(ref.blobStoreName()).delete(ref);
        } catch (RuntimeException e) {
            log.warn("Failed to delete blob {}: {}", blobRef, e.getMessage());
            return false;
        }
    }
}
