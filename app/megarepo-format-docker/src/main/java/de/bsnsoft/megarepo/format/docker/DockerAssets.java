package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.repository.UnreferencedBlobs;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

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
 *   <li>A blob is deleted after the row, and only if no other row uses it
 *       ({@link UnreferencedBlobs}).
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

    record StoredRow(UUID id, String path, String blobRef) {}

    /** Some names in the order of the protocol, and whether there are more behind them. */
    record Names(List<String> names, boolean more) {}

    private static final RowMapper<StoredRow> ROW = (rs, number) -> new StoredRow(
            rs.getObject("id", UUID.class), rs.getString("path"), rs.getString("blob_ref"));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final BlobStoreManager blobStoreManager;
    private final UnreferencedBlobs unreferencedBlobs;

    public DockerAssets(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            BlobStoreManager blobStoreManager,
            UnreferencedBlobs unreferencedBlobs) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        // A blob may only be deleted after a commit, so a commit must not be left to a caller.
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.blobStoreManager = blobStoreManager;
        this.unreferencedBlobs = unreferencedBlobs;
    }

    static String manifestPath(String image, String reference) {
        return "v2/" + image + "/manifests/" + reference;
    }

    static String blobPath(String image, String digest) {
        return "v2/" + image + "/blobs/" + digest;
    }

    // ---- Push ----

    /**
     * Stores a layer or config. The caller has checked that the content matches the digest.
     *
     * <p>If the image has this blob already, that one is kept.
     */
    void storeBlob(RepositoryConfig repo, String image, String digest, Path content, Origin origin) {
        if (keepExisting(repo, blobPath(image, digest))) {
            return;
        }
        long size;
        BlobRef stored;
        try (InputStream in = Files.newInputStream(content)) {
            size = Files.size(content);
            stored = blobStoreManager.get(repo.blobStoreName()).store(in, size, Map.of("Content-Type", BLOB_TYPE));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store blob " + digest, e);
        }
        String blobRef = stored.toExternalForm();
        try {
            transaction.executeWithoutResult(status -> putBlob(repo, image, digest, blobRef, size, origin));
        } finally {
            // Another push of the same layer can have been faster, or the transaction has failed.
            unreferencedBlobs.delete(blobRef);
        }
    }

    private boolean keepExisting(RepositoryConfig repo, String path) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            List<StoredRow> own = lock(repo.id(), List.of(path));
            if (own.isEmpty() || !hasContent(own.getFirst())) {
                return false;
            }
            touch(own);
            return true;
        }));
    }

    /**
     * Gives the row of a layer this blob, unless it has a usable one. That one stays, because
     * another push may be adding a row for it right now (rule 2 only protects against
     * deleting the row, not against changing it).
     */
    private void putBlob(
            RepositoryConfig repo, String image, String digest, String blobRef, Long size, Origin origin) {
        String path = blobPath(image, digest);
        String before = put(repo, path, blobRef, BLOB_TYPE, size, digest, origin);
        if (before != null && hasContent(before)) {
            jdbc.update(
                    "UPDATE assets SET blob_ref = ? WHERE repository_id = ? AND path = ?", before, repo.id(), path);
        }
    }

    /**
     * Makes a blob of the repository available in another image without uploading it again.
     *
     * @return whether the repository has such a blob
     */
    boolean mountBlob(RepositoryConfig repo, String image, String digest, Origin origin) {
        return Boolean.TRUE.equals(transaction.execute(status ->
                linkBlobs(repo, image, List.of(digest), origin).isEmpty()));
    }

    /**
     * Stores a manifest under its digest and, if it was pushed with a tag, under that.
     *
     * <p>Every blob the manifest needs gets a row in this image. A client does not upload a
     * layer it finds in the registry, and it finds those of other images as well; without a
     * row of its own, this image would lose the layer together with the other one.
     *
     * @param tag {@code null} if the manifest was pushed by its digest
     * @return the blobs that are missing. If there are any, nothing has been stored
     */
    Set<String> storeManifest(
            RepositoryConfig repo,
            String image,
            String tag,
            String digest,
            String contentType,
            byte[] manifest,
            DockerManifestContent content,
            Origin origin) {
        List<String> unused = new ArrayList<>();
        String[] stored = new String[1];
        boolean committed = false;
        try {
            Set<String> missing = transaction.execute(status -> {
                Set<String> wanted = new TreeSet<>(content.requiredBlobs());
                wanted.addAll(content.children());
                Set<String> unknown = linkBlobs(repo, image, wanted, origin);
                unknown.retainAll(content.requiredBlobs());
                if (!unknown.isEmpty()) {
                    status.setRollbackOnly();
                    return unknown;
                }
                // A cleanup that has just found these unused does not delete them after this.
                touch(lock(
                        repo.id(),
                        content.children().stream().map(child -> manifestPath(image, child)).toList()));

                String blobRef = existingContent(repo, manifestPath(image, digest));
                if (blobRef == null) {
                    blobRef = blobStoreManager
                            .get(repo.blobStoreName())
                            .store(new ByteArrayInputStream(manifest), manifest.length,
                                    Map.of("Content-Type", contentType))
                            .toExternalForm();
                    stored[0] = blobRef;
                }
                unused.add(put(repo, manifestPath(image, digest), blobRef, contentType, manifest.length, digest, origin));
                if (tag != null) {
                    unused.add(put(repo, manifestPath(image, tag), blobRef, contentType, manifest.length, digest, origin));
                }
                return Set.of();
            });
            committed = missing.isEmpty();
            return missing;
        } finally {
            if (committed) {
                deleteUnused(unused);
            } else {
                unreferencedBlobs.delete(stored[0]);
            }
        }
    }

    /**
     * Points a tag to a manifest the image has already.
     *
     * @return {@code false} if it does not, or not any more
     */
    boolean tagManifest(RepositoryConfig repo, String image, String tag, String digest, Origin origin) {
        List<String> unused = new ArrayList<>();
        boolean done = Boolean.TRUE.equals(transaction.execute(status -> {
            String blobRef = existingContent(repo, manifestPath(image, digest));
            if (blobRef == null) {
                return false;
            }
            Map<String, Object> manifest = jdbc.queryForMap(
                    "SELECT content_type, size FROM assets WHERE repository_id = ? AND path = ?",
                    repo.id(), manifestPath(image, digest));
            unused.add(put(
                    repo,
                    manifestPath(image, tag),
                    blobRef,
                    (String) manifest.get("content_type"),
                    (Long) manifest.get("size"),
                    digest,
                    origin));
            return true;
        }));
        deleteUnused(unused);
        return done;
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
    private Set<String> linkBlobs(RepositoryConfig repo, String image, Collection<String> digests, Origin origin) {
        // Always in the same order, so that two pushes wait for each other instead of blocking each other.
        Set<String> missing = new TreeSet<>(digests);
        List<StoredRow> own = lock(repo.id(), missing.stream().map(digest -> blobPath(image, digest)).toList())
                .stream()
                .filter(this::hasContent)
                .toList();
        touch(own);
        own.forEach(row -> missing.remove(row.path().substring(row.path().lastIndexOf('/') + 1)));
        missing.removeIf(digest -> linkCopy(repo, image, digest, origin));
        return missing;
    }

    private boolean linkCopy(RepositoryConfig repo, String image, String digest, Origin origin) {
        String checksum = DockerDigest.hex(digest).orElse(null);
        if (checksum == null) {
            return false;
        }
        List<StoredRow> copies = jdbc.query(
                """
                SELECT id, path, blob_ref FROM assets
                WHERE repository_id = ? AND checksum_sha256 = ? AND strpos(path, '/blobs/') > 0
                ORDER BY id
                """,
                ROW, repo.id(), checksum);
        for (StoredRow copy : copies) {
            // This lock keeps the row from being deleted. It does not wait for other pushes.
            List<Long> size = jdbc.queryForList(
                    "SELECT size FROM assets WHERE id = ? AND blob_ref = ? FOR KEY SHARE",
                    Long.class, copy.id(), copy.blobRef());
            if (!size.isEmpty() && hasContent(copy)) {
                putBlob(repo, image, digest, copy.blobRef(), size.getFirst(), origin);
                return true;
            }
        }
        return false;
    }

    /** The blob of this row, which cannot be deleted before the transaction ends. */
    private String existingContent(RepositoryConfig repo, String path) {
        return lock(repo.id(), List.of(path)).stream()
                .filter(this::hasContent)
                .map(StoredRow::blobRef)
                .findFirst()
                .orElse(null);
    }

    /**
     * Creates or changes the row at this path.
     *
     * @return the blob the row had before, {@code null} if it is new
     */
    private String put(
            RepositoryConfig repo,
            String path,
            String blobRef,
            String contentType,
            Number size,
            String digest,
            Origin origin) {
        String checksum = DockerDigest.hex(digest).orElseThrow();
        while (true) {
            List<StoredRow> existing = lock(repo.id(), List.of(path));
            if (!existing.isEmpty()) {
                jdbc.update(
                        """
                        UPDATE assets SET blob_ref = ?, content_type = ?, size = ?, checksum_sha256 = ?,
                            created_by = ?, created_by_ip = ?, last_modified = now(), updated_at = now()
                        WHERE id = ?
                        """,
                        blobRef, contentType, size, checksum, origin.user(), origin.ip(), existing.getFirst().id());
                String before = existing.getFirst().blobRef();
                return blobRef.equals(before) ? null : before;
            }
            int inserted = jdbc.update(
                    """
                    INSERT INTO assets (repository_id, format, path, blob_ref, content_type, size, checksum_sha256,
                        created_by, created_by_ip, last_modified, created_at, updated_at)
                    VALUES (?, 'docker', ?, ?, ?, ?, ?, ?, ?, now(), now(), now())
                    ON CONFLICT (repository_id, path) DO NOTHING
                    """,
                    repo.id(), path, blobRef, contentType, size, checksum, origin.user(), origin.ip());
            if (inserted == 1) {
                return null;
            }
            // Somebody else has just created it.
        }
    }

    private List<StoredRow> lock(UUID repositoryId, List<String> paths) {
        if (paths.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                connection -> {
                    var statement = connection.prepareStatement(
                            """
                            SELECT id, path, blob_ref FROM assets
                            WHERE repository_id = ? AND path = ANY (?)
                            ORDER BY id FOR NO KEY UPDATE
                            """);
                    statement.setObject(1, repositoryId);
                    statement.setArray(2, connection.createArrayOf("text", paths.toArray()));
                    return statement;
                },
                ROW);
    }

    private void touch(List<StoredRow> rows) {
        rows.forEach(row -> jdbc.update("UPDATE assets SET updated_at = now() WHERE id = ?", row.id()));
    }

    boolean hasContent(StoredRow row) {
        return hasContent(row.blobRef());
    }

    boolean hasContent(String blobRef) {
        if (blobRef == null) {
            return false;
        }
        BlobRef ref = BlobRef.parse(blobRef);
        return blobStoreManager.get(ref.blobStoreName()).exists(ref);
    }

    // ---- Proxy ----

    /**
     * Stores a manifest of the upstream. Its layers are fetched when a client asks for them.
     *
     * @param tag {@code null} if it was requested by its digest
     */
    void cacheManifest(
            RepositoryConfig repo, String image, String tag, String digest, String contentType, byte[] manifest) {
        storeManifest(repo, image, tag, digest, contentType, manifest, DockerManifestContent.EMPTY, Origin.PROXY);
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
        List<String> blobRefs = transaction.execute(status -> {
            if (checksum == null) {
                return delete("repository_id = ? AND path = ?", repositoryId, manifestPath(image, reference));
            }
            // First the manifest alone: a push that is just adding a tag to it has locked this
            // row, and the next statement has to see that tag.
            List<String> manifest =
                    delete("repository_id = ? AND path = ?", repositoryId, manifestPath(image, reference));
            List<String> tags = delete(
                    "repository_id = ? AND checksum_sha256 = ? AND starts_with(path, ?)",
                    repositoryId, checksum, manifestPath(image, ""));
            manifest.addAll(tags);
            return manifest;
        });
        deleteUnused(blobRefs);
        return !blobRefs.isEmpty();
    }

    /** Deletes a layer or config from this image. Other images keep theirs. */
    boolean deleteBlob(UUID repositoryId, String image, String digest) {
        List<String> blobRefs = transaction.execute(status ->
                delete("repository_id = ? AND path = ?", repositoryId, blobPath(image, digest)));
        deleteUnused(blobRefs);
        return !blobRefs.isEmpty();
    }

    private List<String> delete(String condition, Object... arguments) {
        return new ArrayList<>(jdbc.query(
                "DELETE FROM assets WHERE " + condition + " RETURNING blob_ref",
                (rs, number) -> Objects.requireNonNullElse(rs.getString(1), ""),
                arguments));
    }

    private void deleteUnused(List<String> blobRefs) {
        blobRefs.stream()
                .filter(blobRef -> blobRef != null && !blobRef.isEmpty())
                .collect(Collectors.toSet())
                .forEach(unreferencedBlobs::delete);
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
        BlobRef ref = BlobRef.parse(blobRef);
        Optional<Blob> stored = blobStoreManager.get(ref.blobStoreName()).get(ref);
        if (stored.isEmpty()) {
            throw new IOException("blob " + blobRef + " is missing");
        }
        try (Blob blob = stored.get()) {
            return blob.inputStream().readAllBytes();
        }
    }

    /** Layers and configs nobody has pushed, asked for or mounted since. */
    List<StoredRow> blobsUntouchedSince(UUID repositoryId, Instant cutoff) {
        return jdbc.query(
                """
                SELECT id, path, blob_ref FROM assets
                WHERE repository_id = ? AND strpos(path, '/blobs/') > 0 AND updated_at < ?
                """,
                ROW, repositoryId, Timestamp.from(cutoff));
    }

    /** @return {@code false} if a push has claimed the row in the meantime */
    boolean deleteIfUntouchedSince(StoredRow row, Instant cutoff) {
        Integer deleted = transaction.execute(status -> jdbc.update(
                "DELETE FROM assets WHERE id = ? AND updated_at < ? AND blob_ref IS NOT DISTINCT FROM ?",
                row.id(), Timestamp.from(cutoff), row.blobRef()));
        if (deleted == null || deleted == 0) {
            return false;
        }
        unreferencedBlobs.delete(row.blobRef());
        return true;
    }
}
