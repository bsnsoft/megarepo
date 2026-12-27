package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Reads the content of assets, without the rest of {@link AssetStore}. That is what the rules of
 * the firewall need, which the asset store in turn asks before it stores something.
 */
@Component
public class AssetContents {

    private final BlobStoreManager blobStores;

    public AssetContents(BlobStoreManager blobStores) {
        this.blobStores = blobStores;
    }

    /** The content of an asset; empty if it has none, or if it is missing from the blob store. */
    public Optional<Blob> open(AssetEntity asset) {
        return asset.getBlobRef() == null ? Optional.empty() : open(asset.getBlobRef());
    }

    /** @param blobRef as in {@code assets.blob_ref} */
    Optional<Blob> open(String blobRef) {
        // The blob store the content is in, which need not be the one the repository uses today.
        BlobRef ref = BlobRef.parse(blobRef);
        return blobStores.get(ref.blobStoreName()).get(ref);
    }

    boolean exist(String blobRef) {
        if (blobRef == null) {
            return false;
        }
        BlobRef ref = BlobRef.parse(blobRef);
        return blobStores.get(ref.blobStoreName()).exists(ref);
    }
}
