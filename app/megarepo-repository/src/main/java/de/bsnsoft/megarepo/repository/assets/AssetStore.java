package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.assets.AssetRows.StoredRow;
import de.bsnsoft.megarepo.repository.firewall.FirewallUploadGate;
import de.bsnsoft.megarepo.repository.firewall.UploadBlockedException;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The one way in which artifacts are stored, replaced, read and deleted.
 *
 * <p>An artifact is a row in {@code assets} and a blob, and nothing makes the two change
 * together. What this class guarantees, however a process or a connection ends, is that a row
 * never refers to a blob that is not there. It does so by the order of the steps:
 *
 * <ol>
 *   <li>The write policy and the firewall are asked, before the content is transferred.
 *   <li>The content is streamed into a new blob. It is complete and on the disk when the next step
 *       begins.
 *   <li>One short transaction creates or changes the component and the rows. Whether a file may be
 *       replaced is decided here again, with the row locked: another upload may have been faster.
 *   <li>The blob a row had before is noted for deletion in the same transaction, by the database
 *       itself, and deleted when the grace period is over. See {@link BlobDeletions}.
 * </ol>
 *
 * <p>If the process dies in between, what remains is a blob nobody uses. {@link BlobStoreCheck}
 * finds it.
 */
@Service
public class AssetStore {

    private static final Logger log = LoggerFactory.getLogger(AssetStore.class);

    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /** PostgreSQL ends one of two transactions that wait for each other. It can simply try again. */
    private static final int ATTEMPTS = 5;

    private final BlobStoreManager blobStores;
    private final AssetContents contents;
    private final BlobDeletions deletions;
    private final AssetRows rows;
    private final AssetJpaRepository assets;
    private final FirewallUploadGate firewall;
    private final DownloadTracker downloads;
    private final TransactionTemplate transaction;

    public AssetStore(
            BlobStoreManager blobStores,
            AssetContents contents,
            BlobDeletions deletions,
            AssetRows rows,
            AssetJpaRepository assets,
            FirewallUploadGate firewall,
            DownloadTracker downloads,
            PlatformTransactionManager transactionManager) {
        this.blobStores = blobStores;
        this.contents = contents;
        this.deletions = deletions;
        this.rows = rows;
        this.assets = assets;
        this.firewall = firewall;
        this.downloads = downloads;
        this.transaction = new TransactionTemplate(transactionManager);
        // What becomes of a blob depends on whether the commit has succeeded, so it must not be
        // left to a transaction of the caller.
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ---- Store ----

    /**
     * Stores an upload.
     *
     * @return {@link CreatedResponse} with the path of the first file, or the refusal. A refused
     *     upload has changed nothing, and its content has been read to the end: a client that is
     *     still sending when the connection closes reports a broken pipe instead of the reason
     * @throws UploadBlockedException if the firewall refuses it. Nothing has changed, but the
     *     content may not have been read
     */
    public FormatResponse store(AssetUpload upload) {
        return store(List.of(upload), components -> {});
    }

    /**
     * Stores several components together, or none of them.
     *
     * @param afterwards runs in the same transaction, with the ids of the components in the order of
     *     the uploads
     */
    public FormatResponse store(List<AssetUpload> uploads, Consumer<List<UUID>> afterwards) {
        Optional<FormatResponse> refusal = refusal(uploads);
        if (refusal.isPresent()) {
            uploads.forEach(AssetStore::skipContent);
            return refusal.get();
        }
        uploads.stream().filter(upload -> !upload.isIdentifiedByDigest()).forEach(this::askFirewall);
        try {
            receiveAndRecord(uploads, afterwards, true);
        } catch (RefusedException e) {
            return e.response;
        }
        return new CreatedResponse(uploads.getFirst().path(), Map.of());
    }

    /**
     * Stores what MegaRepo has fetched or generated itself. Neither the write policy nor the
     * firewall has a say in it, because nobody uploads it; a proxied artifact is judged when a
     * client asks for it.
     *
     * <p>If the asset has the same content already, it keeps its blob. The metadata of a proxy is
     * fetched every few minutes and seldom changes.
     *
     * @return the blob the first file has now
     */
    public String record(AssetUpload upload) {
        return receiveAndRecord(List.of(upload.replace(ReplaceRule.ALWAYS)), components -> {}, false);
    }

    /**
     * Notes attributes of assets, also of those whose content has not been fetched yet.
     *
     * @param attributes by path; what an asset has beyond these stays
     */
    public void describe(RepositoryConfig repo, String user, Map<String, Map<String, Object>> attributes) {
        inTransaction(List.of(), rows -> {
            rows.describe(repo.id(), repo.format(), user, new TreeMap<>(attributes));
            return null;
        });
    }

    /**
     * What the write policy says about an upload, before anything has been transferred. {@link
     * #store} asks by itself; this is for a format that stores several uploads and wants to refuse
     * all of them if it has to refuse one.
     */
    public Optional<FormatResponse> refusal(List<AssetUpload> uploads) {
        return uploads.stream().map(this::refusal).flatMap(Optional::stream).findFirst();
    }

    private Optional<FormatResponse> refusal(AssetUpload upload) {
        RepositoryConfig repo = upload.repository();
        return WritePolicyGuard.refuseWrite(repo).or(() -> upload.files().stream()
                .map(AssetUpload.File::path)
                .filter(path -> assets.findByRepositoryIdAndPath(repo.id(), path)
                        .filter(asset -> asset.getBlobRef() != null)
                        .isPresent())
                .map(path -> upload.replaceRule().refuse(repo, path))
                .flatMap(Optional::stream)
                .findFirst());
    }

    /**
     * Lets the firewall judge a component before its content is there; {@link #store} does so by
     * itself.
     *
     * @throws UploadBlockedException if it refuses the component
     */
    public void askFirewall(AssetUpload upload) {
        if (upload.component() != null) {
            firewall.check(upload.repository(), upload.path(), upload.component(), () -> null);
        }
    }

    private static void skipContent(AssetUpload upload) {
        for (AssetUpload.File file : upload.files()) {
            if (file.content() != null) {
                try {
                    file.content().writeTo(OutputStream.nullOutputStream());
                } catch (IOException e) {
                    // The client is gone, so there is nobody left to answer.
                }
            }
        }
    }

    /**
     * @param uploaded whether a client has uploaded this, and not MegaRepo fetched or generated it
     * @return the blob the first file has now
     */
    private String receiveAndRecord(List<AssetUpload> uploads, Consumer<List<UUID>> afterwards, boolean uploaded) {
        Map<AssetUpload.File, StagedBlob> contents = new LinkedHashMap<>();
        List<StagedBlob> own = new ArrayList<>();
        try {
            for (AssetUpload upload : uploads) {
                for (AssetUpload.File file : upload.files()) {
                    StagedBlob content = file.staged();
                    if (content == null) {
                        content = receive(upload.repository(), file.contentType(), file.content());
                        own.add(content);
                    }
                    contents.put(file, content);
                }
                if (uploaded && upload.isIdentifiedByDigest() && upload.component() != null) {
                    String sha256 = contents.get(upload.files().getFirst()).checksums().get("sha256");
                    firewall.check(upload.repository(), upload.path(), upload.component(), () -> sha256);
                }
            }
            return inTransaction(contents.values(), rows -> {
                List<UUID> components = new ArrayList<>();
                List<String> blobRefs = new ArrayList<>();
                for (AssetUpload upload : uploads) {
                    UUID component = upload.component() == null ? null : rows.putComponent(
                            upload.repository().id(), upload.repository().format(), upload.component(),
                            upload.attributes());
                    components.add(component);
                    for (AssetUpload.File file : upload.files()) {
                        blobRefs.add(put(rows, upload, file, component, contents.get(file), uploaded));
                    }
                }
                afterwards.accept(components);
                return blobRefs.getFirst();
            });
        } finally {
            own.forEach(StagedBlob::close);
        }
    }

    /** @return the blob the asset has now */
    private String put(
            AssetRows rows,
            AssetUpload upload,
            AssetUpload.File file,
            UUID component,
            StagedBlob content,
            boolean uploaded) {
        RepositoryConfig repo = upload.repository();
        if (!uploaded) {
            for (StoredRow stored : rows.lock(repo.id(), List.of(file.path()))) {
                if (Objects.equals(stored.sha256(), content.checksums().get("sha256"))
                        && hasContent(stored.blobRef())) {
                    rows.renew(stored.id(), component, file.contentType());
                    return stored.blobRef();
                }
            }
        }
        var row = new AssetRows.NewRow(
                repo.id(), repo.format(), component, file.path(), content.blobRef(), file.contentType(),
                content.size(), content.checksums(), upload.isGenerated(), upload.user(), upload.ip());
        // Another upload of the same file may have finished while this one was transferred.
        Optional<FormatResponse> refusal = rows.put(row, stored -> stored.blobRef() == null
                ? Optional.empty()
                : upload.replaceRule().refuse(repo, file.path()));
        if (refusal.isPresent()) {
            throw new RefusedException(refusal.get());
        }
        return row.blobRef();
    }

    /** Ends the transaction without a commit, so that the component is not created either. */
    private static final class RefusedException extends RuntimeException {

        private final transient FormatResponse response;

        RefusedException(FormatResponse response) {
            super(null, null, false, false);
            this.response = response;
        }
    }

    // ---- The steps, for formats with rules of their own ----

    /**
     * Streams content into the blob store of the repository. It has to be closed; what no asset has
     * been recorded with by then is deleted again.
     */
    public StagedBlob receive(RepositoryConfig repo, String contentType, BlobContent content) {
        BlobStore blobStore = blobStores.get(repo.blobStoreName());
        return new StagedBlob(blobStore, deletions, blobStore.write(content, contentType));
    }

    /**
     * Changes assets in a transaction of its own.
     *
     * @param contents the blobs the changed assets may refer to. Those that no asset has afterwards
     *     are deleted when they are closed
     * @param change   may run more than once, each time after a rollback
     */
    public <T> T inTransaction(Collection<StagedBlob> contents, Function<AssetRows, T> change) {
        for (int attempt = 1; ; attempt++) {
            try {
                T result = transaction.execute(status -> {
                    T changed = change.apply(rows);
                    Set<String> used = rows.used(contents.stream().map(StagedBlob::blobRef).toList());
                    contents.forEach(content -> content.committing(used.contains(content.blobRef())));
                    return changed;
                });
                contents.forEach(StagedBlob::committed);
                return result;
            } catch (ConcurrencyFailureException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                log.debug("Trying again, because another transaction was in the way: {}", e.getMessage());
            }
        }
    }

    // ---- Read ----

    /** See {@link AssetContents#open(AssetEntity)}. */
    public Optional<Blob> open(AssetEntity asset) {
        return contents.open(asset);
    }

    /** @param blobRef as in {@code assets.blob_ref} */
    public Optional<Blob> open(String blobRef) {
        return contents.open(blobRef);
    }

    public boolean hasContent(String blobRef) {
        return contents.exist(blobRef);
    }

    /** Answers a download with the content of an asset, and notes that it has been used. */
    public FormatResponse serve(AssetEntity asset) {
        Optional<Blob> content = open(asset);
        if (content.isEmpty()) {
            // Replaced since the asset was read, and the old content is gone already.
            AssetEntity current = assets.findById(asset.getId()).orElse(asset);
            if (!Objects.equals(current.getBlobRef(), asset.getBlobRef())) {
                asset = current;
                content = open(asset);
            }
        }
        if (content.isEmpty()) {
            return new NotFoundResponse((asset.getBlobRef() == null ? "Asset has no content: " : "Blob not found: ")
                    + asset.getPath());
        }
        downloads.recordDownload(asset);
        Blob blob = content.get();
        return new ContentResponse(
                blob.inputStream(),
                asset.getContentType() != null ? asset.getContentType() : DEFAULT_CONTENT_TYPE,
                asset.getSize() != null ? asset.getSize() : blob.properties().size(),
                Map.of(),
                checksums(asset));
    }

    private static Map<String, String> checksums(AssetEntity asset) {
        Map<String, String> checksums = new HashMap<>();
        checksums.put("md5", asset.getChecksumMd5());
        checksums.put("sha1", asset.getChecksumSha1());
        checksums.put("sha256", asset.getChecksumSha256());
        checksums.put("sha512", asset.getChecksumSha512());
        checksums.values().removeIf(Objects::isNull);
        return checksums;
    }

    // ---- Delete ----

    /**
     * Deletes an asset, and its component if it was the last one.
     *
     * @return whether there was such an asset
     */
    public boolean delete(UUID assetId) {
        return inTransaction(List.of(), rows -> rows.deleteWithComponents("id = ?", assetId)) > 0;
    }

    /** The same for the asset at this path. */
    public boolean delete(UUID repositoryId, String path) {
        return inTransaction(List.of(), rows ->
                rows.deleteWithComponents("repository_id = ? AND path = ?", repositoryId, path)) > 0;
    }

    /** Deletes a component with all its assets. Returns whether there was such a component. */
    public boolean deleteComponent(UUID componentId) {
        return deleteComponent(componentId, List.of());
    }

    /**
     * The same for a format that does not link all assets to their component.
     *
     * @param unlinked assets that go with it, such as the tag of an image
     */
    public boolean deleteComponent(UUID componentId, Collection<UUID> unlinked) {
        return inTransaction(List.of(), rows -> {
            boolean existed = rows.deleteComponent(componentId);
            if (existed && !unlinked.isEmpty()) {
                rows.delete("id = ANY (?)", (Object) unlinked.toArray(UUID[]::new));
            }
            return existed;
        });
    }

    /** Deletes those of the components that have no assets, and returns how many of them there were. */
    public int deleteEmptyComponents(Collection<UUID> componentIds) {
        return inTransaction(List.of(), rows -> rows.deleteEmptyComponents(componentIds));
    }

    /** Deletes these assets, and returns how many of them there were. */
    public int deleteAll(Collection<UUID> assetIds) {
        return assetIds.isEmpty()
                ? 0
                : inTransaction(List.of(), rows -> rows.delete("id = ANY (?)", (Object) assetIds.toArray(UUID[]::new)));
    }

    /** Empties a repository, and returns how many assets there were. Its components stay. */
    public int deleteAll(UUID repositoryId) {
        return inTransaction(List.of(), rows -> rows.delete("repository_id = ?", repositoryId));
    }

    /**
     * Deletes assets that are as the caller has seen them, and the components that have none left.
     * If somebody has uploaded a new version in the meantime, it is left alone.
     *
     * @return those that were deleted
     */
    public List<AssetEntity> deleteUnchanged(Collection<AssetEntity> seen) {
        return inTransaction(List.of(), rows -> {
            List<AssetEntity> deleted = seen.stream()
                    .filter(asset -> rows.delete(
                            "id = ? AND blob_ref IS NOT DISTINCT FROM ? AND updated_at = ?",
                            asset.getId(), asset.getBlobRef(), Timestamp.from(asset.getUpdatedAt())) > 0)
                    .toList();
            rows.deleteEmptyComponents(deleted.stream().map(AssetEntity::getComponentId).filter(Objects::nonNull).toList());
            return deleted;
        });
    }
}
