package de.bsnsoft.megarepo.repository.assets;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.database.entity.InstanceSecretEntity;
import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import de.bsnsoft.megarepo.repository.assets.BlobDeletions.Waiting;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/**
 * Compares the files in the blob stores with the assets in the database.
 *
 * <p>Files no asset uses are what earlier versions left behind whenever an artifact was replaced, or
 * a process that died in the middle of an upload. They are counted, and with {@code
 * megarepo.storage.remove-orphaned-files} noted for deletion, after which {@link BlobDeletions}
 * treats them like the blobs of any deleted artifact: the grace period runs once more, and whether
 * an asset uses them is looked up again.
 *
 * <p>Deleting the wrong file is the one mistake that cannot be made good, so in doubt a file stays:
 *
 * <ul>
 *   <li>A blob counts as used if an asset refers to it under the name of any blob store. Two blob
 *       stores can be the same directory.
 *   <li>If another installation uses the blob store as well, its blobs look like orphans from here,
 *       and nothing is deleted. Every installation leaves a note in the store for that.
 *   <li>If no asset at all has its content in the store, the database is probably a new one.
 *   <li>Files that do not have the name of a blob are only counted.
 * </ul>
 */
@Component
public class BlobStoreCheck {

    private static final Logger log = LoggerFactory.getLogger(BlobStoreCheck.class);

    private static final String INSTALLATION_ID = "installation-id";
    private static final int BATCH = 1000;
    private static final int EXAMPLES = 20;

    /** A blob is written before its asset is recorded. This is how much later that may be, and more. */
    private static final Duration LONGEST_UPLOAD = Duration.ofHours(1);

    private final JdbcTemplate jdbc;
    private final BlobStoreManager blobStores;
    private final BlobDeletions deletions;
    private final InstanceSecretJpaRepository instanceSecrets;
    private final StorageProperties properties;
    private final TemporaryFiles temporaryFiles;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public BlobStoreCheck(
            JdbcTemplate jdbc,
            BlobStoreManager blobStores,
            BlobDeletions deletions,
            InstanceSecretJpaRepository instanceSecrets,
            StorageProperties properties,
            TemporaryFiles temporaryFiles) {
        this.jdbc = jdbc;
        this.blobStores = blobStores;
        this.deletions = deletions;
        this.instanceSecrets = instanceSecrets;
        this.properties = properties;
        this.temporaryFiles = temporaryFiles;
    }

    /**
     * What is known about a blob store.
     *
     * @param checkedAt {@code null} if it has not been checked yet, and then there is no report
     * @param waiting   blobs that are noted for deletion now
     */
    public record Finding(String blobStore, Instant checkedAt, BlobStoreReport report, Waiting waiting) {}

    /** The result of the last check of every blob store. */
    public List<Finding> findings() {
        Map<String, Waiting> waiting = deletions.waiting();
        return jdbc.query("""
                SELECT s.name, c.checked_at, c.report
                FROM blob_stores s LEFT JOIN blob_store_checks c ON c.blob_store_name = s.name
                ORDER BY s.name
                """,
                (rs, number) -> new Finding(
                        rs.getString(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant(),
                        fromJson(rs.getString(3)),
                        waiting.getOrDefault(rs.getString(1), Waiting.NONE)));
    }

    /**
     * Checks all blob stores, and deletes what a killed process has left in the directory for temporary
     * files: uploads that were on their way to one of them.
     *
     * @throws MegaRepoException if one of them could not be checked; the others have been by then
     */
    public void run() {
        temporaryFiles.removeAbandoned();
        List<String> failures = new ArrayList<>();
        for (BlobStore blobStore : blobStores.list()) {
            try {
                BlobStoreReport report = check(blobStore);
                jdbc.update("""
                        INSERT INTO blob_store_checks (blob_store_name, checked_at, report)
                        SELECT name, now(), CAST(? AS jsonb) FROM blob_stores WHERE name = ?
                        ON CONFLICT (blob_store_name) DO UPDATE
                        SET checked_at = EXCLUDED.checked_at, report = EXCLUDED.report
                        """, toJson(report), blobStore.getName());
                describe(blobStore.getName(), report);
            } catch (CancellationException e) {
                throw e;
            } catch (RuntimeException e) {
                log.error("Could not check blob store '{}'", blobStore.getName(), e);
                failures.add("'" + blobStore.getName() + "': " + e.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            throw new MegaRepoException("Could not check blob store " + String.join("; ", failures));
        }
    }

    BlobStoreReport check(BlobStore blobStore) {
        Set<String> installations = blobStore.register(installationId());
        // The list of files can be too long for the memory, and a temporary table lives as long as
        // its connection.
        return jdbc.execute((ConnectionCallback<BlobStoreReport>) connection -> {
            var session = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            session.execute("CREATE TEMPORARY TABLE found_blobs (blob_id TEXT, size BIGINT, written_at TIMESTAMPTZ)");
            try {
                return check(blobStore, installations.size() - 1, session);
            } finally {
                session.execute("DROP TABLE found_blobs");
            }
        });
    }

    private BlobStoreReport check(BlobStore blobStore, int otherInstallations, JdbcTemplate session) {
        String prefix = blobStore.getName() + "@";
        Instant start = Instant.now();
        Instant oldEnough = start.minus(
                properties.deletionGracePeriod().compareTo(LONGEST_UPLOAD) > 0
                        ? properties.deletionGracePeriod()
                        : LONGEST_UPLOAD);
        var files = new Inventory(session, oldEnough);
        blobStore.visit(files);
        files.flush();
        session.execute("ANALYZE found_blobs");

        long blobs = count(session, "SELECT COUNT(*) FROM found_blobs");
        long bytes = count(session, "SELECT COALESCE(SUM(size), 0) FROM found_blobs");

        // Whatever the blob store is called there: BlobRef separates name and id by the first "@".
        session.execute("""
                CREATE TEMPORARY TABLE orphaned_blobs AS
                SELECT f.blob_id, f.size, f.written_at FROM found_blobs f
                WHERE NOT EXISTS (SELECT 1 FROM assets a WHERE split_part(a.blob_ref, '@', 2) = f.blob_id)
                """);
        try {
            boolean anyUsed = count(session, "SELECT COUNT(*) FROM orphaned_blobs") < blobs;
            session.update("""
                    DELETE FROM orphaned_blobs o
                    WHERE o.written_at >= ?
                       OR EXISTS (SELECT 1 FROM blob_deletions d WHERE d.blob_ref = ? || o.blob_id)
                    """, Timestamp.from(oldEnough), prefix);
            long orphaned = count(session, "SELECT COUNT(*) FROM orphaned_blobs");
            long orphanedBytes = count(session, "SELECT COALESCE(SUM(size), 0) FROM orphaned_blobs");
            List<String> examples = session.queryForList(
                    "SELECT blob_id FROM orphaned_blobs ORDER BY size DESC, blob_id LIMIT " + EXAMPLES, String.class);

            boolean remove = properties.removeOrphanedFiles() && orphaned > 0;
            String preventedBy = remove ? reasonNotToRemove(otherInstallations, anyUsed) : null;
            if (remove && preventedBy == null) {
                session.update("""
                        INSERT INTO blob_deletions (blob_ref, size) SELECT ? || blob_id, size FROM orphaned_blobs
                        ON CONFLICT (blob_ref) DO NOTHING
                        """, prefix);
            }
            return new BlobStoreReport(
                    blobs, bytes, orphaned, orphanedBytes, examples, remove && preventedBy == null, preventedBy,
                    assetsWithoutContent(session, blobStore, prefix, start),
                    files.remains, files.remainsBytes, files.foreign, files.foreignBytes, files.foreignExamples);
        } finally {
            session.execute("DROP TABLE orphaned_blobs");
        }
    }

    private static String reasonNotToRemove(int otherInstallations, boolean anyUsed) {
        if (otherInstallations > 0) {
            return "Another MegaRepo installation has used this blob store, and its files look the same. If it is "
                    + "gone, delete its note in 'installations' in the blob store. The one of this installation is "
                    + "named after the entry '" + INSTALLATION_ID + "' in the table instance_secrets";
        }
        return anyUsed
                ? null
                : "None of the files belongs to an artifact in the database. Is it the database that belongs to them?";
    }

    private long assetsWithoutContent(JdbcTemplate session, BlobStore blobStore, String prefix, Instant start) {
        List<String> candidates = session.queryForList("""
                SELECT a.blob_ref FROM assets a
                WHERE starts_with(a.blob_ref, ?) AND a.last_modified < ?
                  AND NOT EXISTS (SELECT 1 FROM found_blobs f WHERE f.blob_id = split_part(a.blob_ref, '@', 2))
                """, String.class, prefix, Timestamp.from(start));
        // Files that changed during the visit may have been left out.
        return candidates.stream().filter(blobRef -> !blobStore.exists(BlobRef.parse(blobRef))).count();
    }

    private static long count(JdbcTemplate session, String sql) {
        Long count = session.queryForObject(sql, Long.class);
        return count == null ? 0 : count;
    }

    /** Takes down what is there, in batches. */
    private static final class Inventory implements BlobStoreVisitor {

        private final JdbcTemplate session;
        private final Instant oldEnough;
        private final List<Object[]> batch = new ArrayList<>(BATCH);

        private long remains;
        private long remainsBytes;
        private long foreign;
        private long foreignBytes;
        private final List<String> foreignExamples = new ArrayList<>();

        Inventory(JdbcTemplate session, Instant oldEnough) {
            this.session = session;
            this.oldEnough = oldEnough;
        }

        @Override
        public void blob(String blobId, long size, Instant writtenAt) {
            batch.add(new Object[] {blobId, size, Timestamp.from(writtenAt)});
            if (batch.size() == BATCH) {
                flush();
            }
        }

        void flush() {
            if (Thread.interrupted()) {
                throw new CancellationException("The check of the blob stores was interrupted");
            }
            session.batchUpdate("INSERT INTO found_blobs (blob_id, size, written_at) VALUES (?, ?, ?)", batch);
            batch.clear();
        }

        /** Without a grace period of their own: no transfer lasts that long without writing. */
        @Override
        public boolean remains(String name, long size, Instant writtenAt) {
            if (!writtenAt.isBefore(oldEnough)) {
                return false;
            }
            remains++;
            remainsBytes += size;
            return true;
        }

        @Override
        public void foreign(String name, long size) {
            foreign++;
            foreignBytes += size;
            if (foreignExamples.size() < EXAMPLES) {
                foreignExamples.add(name);
            }
        }
    }

    /** The same for all instances of an installation, and another one for a new database. */
    private String installationId() {
        instanceSecrets.insertIfAbsent(INSTALLATION_ID, UUID.randomUUID().toString());
        return instanceSecrets.findById(INSTALLATION_ID).map(InstanceSecretEntity::getValue).orElseThrow();
    }

    private void describe(String name, BlobStoreReport report) {
        log.info("Blob store '{}': {} files, {} MB", name, report.blobs(), megabytes(report.bytes()));
        if (report.orphanedBlobs() > 0) {
            String what = report.orphanedBlobs() + " files (" + megabytes(report.orphanedBytes())
                    + " MB) belong to no artifact";
            if (report.orphanedBlobsRemoved()) {
                log.info("Blob store '{}': {} and will be deleted after the grace period", name, what);
            } else if (report.removalPreventedBy() != null) {
                log.warn("Blob store '{}': {}, but are not deleted. {}", name, what, report.removalPreventedBy());
            } else {
                log.info("Blob store '{}': {}. To have them deleted, set megarepo.storage.remove-orphaned-files",
                        name, what);
            }
        }
        if (report.assetsWithoutContent() > 0) {
            log.warn("Blob store '{}': the content of {} artifacts is missing, see GET /api/v1/admin/missing-blobs",
                    name, report.assetsWithoutContent());
        }
        if (report.remainsRemoved() > 0) {
            log.info("Blob store '{}': deleted {} files of transfers that broke off ({} MB)",
                    name, report.remainsRemoved(), megabytes(report.remainsBytes()));
        }
        if (report.foreignFiles() > 0) {
            log.info("Blob store '{}': {} files are not from MegaRepo and stay, for example {}",
                    name, report.foreignFiles(), report.foreignExamples().getFirst());
        }
    }

    private static long megabytes(long bytes) {
        return Math.round(bytes / 1e6);
    }

    private String toJson(BlobStoreReport report) {
        try {
            return objectMapper.writeValueAsString(report);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private BlobStoreReport fromJson(String json) {
        try {
            return json == null ? null : objectMapper.readValue(json, BlobStoreReport.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
