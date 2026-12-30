package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.repository.assets.AssetRows;
import de.bsnsoft.megarepo.repository.assets.AssetRows.NewRow;
import de.bsnsoft.megarepo.repository.assets.AssetRows.StoredRow;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.StagedBlob;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Everything the Docker format changes in the {@code assets} table.
 *
 * <p>An image consists of many rows. Each tag, each manifest and each layer has one:
 * <pre>
 * v2/{image}/manifests/{tag}
 * v2/{image}/manifests/sha256:{digest}
 * v2/{image}/blobs/sha256:{digest}
 * </pre>
 * Rows share blobs: a tag has the blob of the manifest it points to, and a layer mounted
 * into another image has the blob of the original. Three rules keep that safe while images
 * are pushed, deleted and cleaned up at the same time:
 *
 * <ol>
 *   <li>A blob is deleted some time after the row, and only if no other row uses it then. The
 *       {@link AssetStore} takes care of that.
 *   <li>Whoever adds a row for an existing blob holds a lock on a row that has it already.
 *       A delete waits for that lock, and then finds the new row.
 *   <li>A push renews {@code updated_at} of everything it relies on. The garbage collector
 *       deletes a row only if that is older than its grace period at the moment of the
 *       delete, so it cannot take a layer away that a push has just found.
 * </ol>
 */
@Component
public class DockerAssets {

    private static final String BLOB_TYPE = "application/octet-stream";

    /** What a row is recorded with, besides its content. */
    record Origin(String user, String ip) {
        static final Origin PROXY = new Origin("proxy", null);
    }

    /** The content is not what the client or the upstream says it is. */
    static final class WrongDigestException extends IOException {

        private final String actual;
        private final long size;

        WrongDigestException(String actual, long size) {
            super("The content has the digest " + actual);
            this.actual = actual;
            this.size = size;
        }

        String actual() {
            return actual;
        }

        long size() {
            return size;
        }
    }

    /** The tag points to another image, and has to stay where it is. */
    static final class TagExistsException extends RuntimeException {

        TagExistsException(String path) {
            super("The tag " + path + " exists already", null, false, false);
        }
    }

    /** Some names in the order of the protocol, and whether there are more behind them. */
    record Names(List<String> names, boolean more) {}

    private final JdbcTemplate jdbc;
    private final AssetStore assetStore;
    private final DockerCoordinateExtractor coordinateExtractor;

    public DockerAssets(
            JdbcTemplate jdbc, AssetStore assetStore, DockerCoordinateExtractor coordinateExtractor) {
        this.jdbc = jdbc;
        this.assetStore = assetStore;
        this.coordinateExtractor = coordinateExtractor;
    }

    static String manifestPath(String image, String reference) {
        return "v2/" + image + "/manifests/" + reference;
    }

    static String blobPath(String image, String digest) {
        return "v2/" + image + "/blobs/" + digest;
    }

    // ---- Push ----

    /**
     * Stores a layer or config. If the image has this blob already, that one is kept.
     *
     * @return its size
     * @throws WrongDigestException if the content does not match the digest. Nothing has been
     *     stored then
     */
    long storeBlob(RepositoryConfig repo, String image, String digest, BlobContent content, Origin origin)
            throws WrongDigestException {
        try (StagedBlob received = assetStore.receive(repo, BLOB_TYPE, content)) {
            String actual = DockerDigest.PREFIX + received.checksums().get("sha256");
            if (!actual.equals(digest)) {
                throw new WrongDigestException(actual, received.size());
            }
            assetStore.inTransaction(List.of(received), rows -> {
                putBlob(rows, repo, image, digest, received.blobRef(), received.size(), origin);
                return null;
            });
            return received.size();
        }
    }

    /**
     * Gives the row of a layer this blob, unless it has a usable one. That one stays, because
     * another push may be adding a row for it right now (rule 2 only protects against
     * deleting the row, not against changing it).
     */
    private void putBlob(
            AssetRows rows,
            RepositoryConfig repo,
            String image,
            String digest,
            String blobRef,
            Long size,
            Origin origin) {
        rows.put(row(repo, blobPath(image, digest), blobRef, BLOB_TYPE, size, digest, origin),
                        existing -> Optional.of(existing).filter(this::hasContent))
                .ifPresent(existing -> rows.touch(List.of(existing)));
    }

    private static NewRow row(
            RepositoryConfig repo,
            String path,
            String blobRef,
            String contentType,
            Long size,
            String digest,
            Origin origin) {
        return new NewRow(repo.id(), "docker", null, path, blobRef, contentType, size,
                Map.of("sha256", DockerDigest.hex(digest).orElseThrow()), false, origin.user(), origin.ip());
    }

    /**
     * Makes a blob of the repository available in another image without uploading it again.
     *
     * @return whether the repository has such a blob
     */
    boolean mountBlob(RepositoryConfig repo, String image, String digest, Origin origin) {
        return assetStore.inTransaction(
                List.of(), rows -> linkBlobs(rows, repo, image, List.of(digest), origin).isEmpty());
    }

    /**
     * Stores a manifest under its digest and, if it was pushed with a tag, under that.
     *
     * <p>Every blob the manifest needs gets a row in this image. A client does not upload a
     * layer it finds in the registry, and it finds those of other images as well; without a
     * row of its own, this image would lose the layer together with the other one.
     *
     * @param tag        {@code null} if the manifest was pushed by its digest
     * @param mayMoveTag whether a tag may be taken from the image it points to now. That is decided
     *                   with the row of the tag locked, because another push may have just created it
     * @return the blobs that are missing. If there are any, nothing has been stored
     * @throws TagExistsException if the tag would have to be moved. Nothing has been stored then
     */
    Set<String> storeManifest(
            RepositoryConfig repo,
            String image,
            String tag,
            String digest,
            String contentType,
            byte[] manifest,
            DockerManifestContent content,
            boolean mayMoveTag,
            Origin origin) {
        try (StagedBlob received = assetStore.receive(repo, contentType, BlobContent.of(manifest))) {
            assetStore.inTransaction(List.of(received), rows -> {
                // The entry in the search and in the component list
                coordinateExtractor.extractFromPath(manifestPath(image, tag != null ? tag : digest))
                        .ifPresent(coordinates -> rows.putComponent(repo.id(), "docker", coordinates, null));

                Set<String> wanted = new TreeSet<>(content.requiredBlobs());
                wanted.addAll(content.children());
                Set<String> unknown = linkBlobs(rows, repo, image, wanted, origin);
                unknown.retainAll(content.requiredBlobs());
                if (!unknown.isEmpty()) {
                    throw new MissingBlobsException(unknown);
                }
                // A cleanup that has just found these unused does not delete them after this.
                rows.touch(rows.lock(
                        repo.id(),
                        content.children().stream().map(child -> manifestPath(image, child)).toList()));

                String blobRef = existingContent(rows, repo, manifestPath(image, digest))
                        .orElseGet(received::blobRef);
                for (String reference : tag != null ? List.of(digest, tag) : List.of(digest)) {
                    rows.put(row(repo, manifestPath(image, reference), blobRef, contentType,
                                    received.size(), digest, origin),
                            existing -> mayMoveTag || DockerDigest.hex(digest).equals(Optional.ofNullable(existing.sha256()))
                                    ? Optional.empty()
                                    : Optional.of(existing))
                            .ifPresent(existing -> {
                                throw new TagExistsException(existing.path());
                            });
                }
                return null;
            });
            return Set.of();
        } catch (MissingBlobsException e) {
            return e.digests;
        }
    }

    /** Ends the transaction without a commit. */
    private static final class MissingBlobsException extends RuntimeException {

        private final transient Set<String> digests;

        MissingBlobsException(Set<String> digests) {
            super(null, null, false, false);
            this.digests = digests;
        }
    }

    /**
     * Points a tag to a manifest the image has already.
     *
     * @return {@code false} if it does not, or not any more
     */
    boolean tagManifest(RepositoryConfig repo, String image, String tag, String digest, Origin origin) {
        return assetStore.inTransaction(List.of(), rows -> {
            Optional<String> blobRef = existingContent(rows, repo, manifestPath(image, digest));
            if (blobRef.isEmpty()) {
                return false;
            }
            Map<String, Object> manifest = jdbc.queryForMap(
                    "SELECT content_type, size FROM assets WHERE repository_id = ? AND path = ?",
                    repo.id(), manifestPath(image, digest));
            rows.put(row(repo, manifestPath(image, tag), blobRef.get(), (String) manifest.get("content_type"),
                    (Long) manifest.get("size"), digest, origin), existing -> Optional.empty());
            return true;
        });
    }

    /**
     * Notes that a client has been told this blob exists, and therefore will not upload it.
     * From now on the grace period of the garbage collector starts again.
     */
    void announced(UUID assetId) {
        jdbc.update(
                "UPDATE assets SET updated_at = now() WHERE id = ? AND updated_at < now() - INTERVAL '1 minute'",
                assetId);
    }

    /**
     * Gives the image a row for each of these blobs, or renews the one it has.
     *
     * @return the digests of which the repository has no usable copy
     */
    private Set<String> linkBlobs(
            AssetRows rows, RepositoryConfig repo, String image, Collection<String> digests, Origin origin) {
        // Always in the same order, so that two pushes wait for each other instead of blocking each other.
        Set<String> missing = new TreeSet<>(digests);
        List<StoredRow> own = rows.lock(repo.id(), missing.stream().map(digest -> blobPath(image, digest)).toList())
                .stream()
                .filter(this::hasContent)
                .toList();
        rows.touch(own);
        own.forEach(row -> missing.remove(row.path().substring(row.path().lastIndexOf('/') + 1)));
        missing.removeIf(digest -> linkCopy(rows, repo, image, digest, origin));
        return missing;
    }

    private boolean linkCopy(AssetRows rows, RepositoryConfig repo, String image, String digest, Origin origin) {
        String checksum = DockerDigest.hex(digest).orElse(null);
        if (checksum == null) {
            return false;
        }
        List<StoredRow> copies = jdbc.query(
                """
                SELECT id, path, blob_ref, checksum_sha256 FROM assets
                WHERE repository_id = ? AND checksum_sha256 = ? AND strpos(path, '/blobs/') > 0
                ORDER BY id
                """,
                AssetRows.STORED_ROW, repo.id(), checksum);
        for (StoredRow copy : copies) {
            // This lock keeps the row from being deleted. It does not wait for other pushes.
            List<Long> size = jdbc.queryForList(
                    "SELECT size FROM assets WHERE id = ? AND blob_ref = ? FOR KEY SHARE",
                    Long.class, copy.id(), copy.blobRef());
            if (!size.isEmpty() && hasContent(copy)) {
                putBlob(rows, repo, image, digest, copy.blobRef(), size.getFirst(), origin);
                return true;
            }
        }
        return false;
    }

    /** The blob of this row, which cannot be deleted before the transaction ends. */
    private Optional<String> existingContent(AssetRows rows, RepositoryConfig repo, String path) {
        return rows.lock(repo.id(), List.of(path)).stream()
                .filter(this::hasContent)
                .map(StoredRow::blobRef)
                .findFirst();
    }

    private boolean hasContent(StoredRow row) {
        return assetStore.hasContent(row.blobRef());
    }

    // ---- Proxy ----

    /**
     * Stores a manifest of the upstream. Its layers are fetched when a client asks for them.
     *
     * @param tag {@code null} if it was requested by its digest
     */
    void cacheManifest(
            RepositoryConfig repo, String image, String tag, String digest, String contentType, byte[] manifest) {
        storeManifest(
                repo, image, tag, digest, contentType, manifest, DockerManifestContent.EMPTY, true, Origin.PROXY);
    }

    /** The upstream has confirmed that the tag still points to the same manifest. */
    void confirmed(UUID assetId) {
        jdbc.update("UPDATE assets SET last_modified = now(), updated_at = now() WHERE id = ?", assetId);
    }

    // ---- Lists ----

    /** @param limit {@code null} for all */
    Names images(UUID repositoryId, Integer limit, String after) {
        return names(
                """
                SELECT DISTINCT substr(path, 4, strpos(path, '/manifests/') - 4) COLLATE "C" AS name
                FROM assets
                WHERE repository_id = ? AND starts_with(path, 'v2/') AND strpos(path, '/manifests/') > 4
                """,
                List.of(repositoryId), limit, after);
    }

    boolean hasImage(UUID repositoryId, String image) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM assets WHERE repository_id = ? AND starts_with(path, ?))",
                Boolean.class, repositoryId, manifestPath(image, "")));
    }

    /** @param limit {@code null} for all */
    Names tags(UUID repositoryId, String image, Integer limit, String after) {
        String prefix = manifestPath(image, "");
        return names(
                """
                SELECT substr(path, ?) COLLATE "C" AS name FROM assets
                WHERE repository_id = ? AND starts_with(path, ?) AND NOT starts_with(path, ?)
                """,
                List.of(prefix.length() + 1, repositoryId, prefix, prefix + DockerDigest.PREFIX), limit, after);
    }

    private Names names(String select, List<Object> arguments, Integer limit, String after) {
        List<Object> all = new ArrayList<>(arguments);
        all.add(after == null ? "" : after);
        // One more than asked for tells whether there is a next page.
        all.add(limit == null ? Long.MAX_VALUE : limit + 1L);
        List<String> found = jdbc.queryForList(
                "SELECT name FROM (" + select + ") AS names WHERE name > ? ORDER BY name LIMIT ?",
                String.class, all.toArray());
        boolean more = limit != null && found.size() > limit;
        return new Names(more ? found.subList(0, limit) : found, more);
    }

    // ---- Delete ----

    /**
     * Deletes a tag, or a manifest together with all tags that point to it. A tag leaves the
     * manifest in place: it can have other tags, belong to an index, or be pulled by digest.
     *
     * @return whether there was anything to delete
     */
    boolean deleteManifest(UUID repositoryId, String image, String reference) {
        String checksum = DockerDigest.hex(reference).orElse(null);
        return assetStore.inTransaction(List.of(), rows -> {
            Set<String> paths = new TreeSet<>(Set.of(manifestPath(image, reference)));
            if (checksum != null) {
                paths.addAll(jdbc.queryForList("""
                        SELECT path FROM assets
                        WHERE repository_id = ? AND checksum_sha256 = ? AND starts_with(path, ?)
                        """, String.class, repositoryId, checksum, manifestPath(image, "")));
            }
            // First the manifest alone: a push that is just adding a tag to it has locked this
            // row, and the next statement has to see that tag.
            int deleted = rows.delete(
                    "repository_id = ? AND path = ?", repositoryId, manifestPath(image, reference));
            if (checksum != null) {
                deleted += rows.delete("repository_id = ? AND checksum_sha256 = ? AND starts_with(path, ?)",
                        repositoryId, checksum, manifestPath(image, ""));
            }
            removeFromLists(rows, repositoryId, paths);
            return deleted > 0;
        });
    }

    /**
     * Removes the entries of deleted tags and manifests from the component list and the search.
     *
     * @return how many there were
     */
    int removeFromLists(UUID repositoryId, Collection<String> deletedPaths) {
        return assetStore.inTransaction(
                List.of(), rows -> removeFromLists(rows, repositoryId, new TreeSet<>(deletedPaths)));
    }

    private int removeFromLists(AssetRows rows, UUID repositoryId, Set<String> deletedPaths) {
        return (int) deletedPaths.stream()
                .filter(path -> coordinateExtractor.extractFromPath(path)
                        .filter(coordinates -> rows.deleteComponent(repositoryId, coordinates, path))
                        .isPresent())
                .count();
    }

    /** Deletes a layer or config from this image. Other images keep theirs. */
    boolean deleteBlob(UUID repositoryId, String image, String digest) {
        return assetStore.delete(repositoryId, blobPath(image, digest));
    }

    // ---- Cleanup and garbage collection ----

    /** A manifest under its digest or a tag; the checksum is without {@code sha256:}. */
    record ManifestRow(String path, String checksum, String blobRef) {}

    List<ManifestRow> manifests(UUID repositoryId) {
        return manifestRows("strpos(path, '/manifests/') > 0 AND repository_id = ?", repositoryId);
    }

    List<ManifestRow> manifests(UUID repositoryId, String image) {
        return manifestRows("repository_id = ? AND starts_with(path, ?)", repositoryId, manifestPath(image, ""));
    }

    private List<ManifestRow> manifestRows(String condition, Object... arguments) {
        return jdbc.query(
                "SELECT path, checksum_sha256, blob_ref FROM assets WHERE " + condition,
                (rs, number) -> new ManifestRow(rs.getString(1), rs.getString(2), rs.getString(3)),
                arguments);
    }

    /** Those of the digests that are stored in the repository, whatever they are and in whichever image. */
    Set<String> known(UUID repositoryId, Collection<String> digests) {
        Object[] checksums = digests.stream().flatMap(digest -> DockerDigest.hex(digest).stream()).toArray();
        return new HashSet<>(jdbc.query(
                connection -> {
                    var statement = connection.prepareStatement(
                            "SELECT DISTINCT checksum_sha256 FROM assets WHERE repository_id = ? AND checksum_sha256 = ANY (?)");
                    statement.setObject(1, repositoryId);
                    statement.setArray(2, connection.createArrayOf("text", checksums));
                    return statement;
                },
                (rs, number) -> DockerDigest.PREFIX + rs.getString(1)));
    }

    /** @throws IOException if the blob is missing or not a manifest */
    DockerManifestContent readManifest(String blobRef) throws IOException {
        return DockerManifestContent.parse(readContent(blobRef));
    }

    /** @throws IOException if the blob is missing */
    byte[] readContent(String blobRef) throws IOException {
        if (blobRef == null) {
            throw new IOException("no content");
        }
        try (Blob blob = assetStore.open(blobRef)
                .orElseThrow(() -> new IOException("blob " + blobRef + " is missing"))) {
            return blob.inputStream().readAllBytes();
        }
    }

    /** Layers and configs nobody has pushed, asked for or mounted since. */
    List<StoredRow> blobsUntouchedSince(UUID repositoryId, Instant cutoff) {
        return jdbc.query(
                """
                SELECT id, path, blob_ref, checksum_sha256 FROM assets
                WHERE repository_id = ? AND strpos(path, '/blobs/') > 0 AND updated_at < ?
                """,
                AssetRows.STORED_ROW, repositoryId, Timestamp.from(cutoff));
    }

    /** @return {@code false} if a push has claimed the row in the meantime */
    boolean deleteIfUntouchedSince(StoredRow row, Instant cutoff) {
        return assetStore.inTransaction(List.of(), rows -> rows.delete(
                "id = ? AND updated_at < ? AND blob_ref IS NOT DISTINCT FROM ?",
                row.id(), Timestamp.from(cutoff), row.blobRef())) > 0;
    }
}
