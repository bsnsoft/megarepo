package de.bsnsoft.megarepo.repository.assets;

import java.util.List;

/**
 * How the files of a blob store and the assets in the database match.
 *
 * @param blobs                 all blobs in the store
 * @param orphanedBlobs         those no asset uses and nobody has noted for deletion, and that are
 *                              older than the grace period
 * @param orphanedExamples      some of them
 * @param orphanedBlobsRemoved  whether this check has noted them for deletion
 * @param removalPreventedBy    why it has not, although {@code
 *                              megarepo.storage.remove-orphaned-files} is on; otherwise {@code null}
 * @param assetsWithoutContent  assets whose blob is missing. {@code
 *                              GET /api/v1/admin/missing-blobs} lists them
 * @param remainsRemoved        files of transfers that broke off, which this check has deleted
 * @param foreignFiles          files MegaRepo has not written. Nothing ever happens to them
 * @param foreignExamples       some of them
 */
public record BlobStoreReport(
        long blobs,
        long bytes,
        long orphanedBlobs,
        long orphanedBytes,
        List<String> orphanedExamples,
        boolean orphanedBlobsRemoved,
        String removalPreventedBy,
        long assetsWithoutContent,
        long remainsRemoved,
        long remainsBytes,
        long foreignFiles,
        long foreignBytes,
        List<String> foreignExamples) {}
