package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * The blobs that are to be deleted: those an asset used that was deleted or got new content.
 *
 * <p>A trigger of the database notes them in {@code blob_deletions}, in the transaction that
 * changes the asset (V27). Here they are deleted, once the grace period is over and if no asset
 * uses them by then.
 *
 * <p>An asset can only start to share a blob with one that has it, and holds a lock on that one
 * until it is committed. So a blob that no asset uses when {@link #purge} looks is never used
 * again.
 */
@Component
@EnableConfigurationProperties(StorageProperties.class)
public class BlobDeletions {

    private static final Logger log = LoggerFactory.getLogger(BlobDeletions.class);

    /** The entries of a batch are locked while its files are deleted. */
    private static final int BATCH = 50;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final BlobStoreManager blobStores;
    private final StorageProperties properties;

    public BlobDeletions(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            BlobStoreManager blobStores,
            StorageProperties properties) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.blobStores = blobStores;
        this.properties = properties;
    }

    /**
     * What a purge has done.
     *
     * @param failed not deleted, because the blob store reported an error; the next run tries again
     */
    public record Purged(long blobs, long bytes, long failed) {}

    /** What is noted for a blob store. The size is that of the assets, as far as it is known. */
    public record Waiting(long blobs, long bytes) {

        static final Waiting NONE = new Waiting(0, 0);
    }

    private record Entry(String blobRef, long size) {}

    /**
     * Notes a blob of which nobody knows whether an asset uses it. It is not looked at within the
     * next hour, however short the grace period: the transaction in question may still be running.
     */
    void markUncertain(String blobRef, long size) {
        try {
            jdbc.update("""
                    INSERT INTO blob_deletions (blob_ref, size, marked_at) VALUES (?, ?, now() + INTERVAL '1 hour')
                    ON CONFLICT (blob_ref) DO NOTHING
                    """, blobRef, size);
        } catch (DataAccessException | TransactionException e) {
            log.warn("The database is not available. If no artifact uses blob {}, the task 'Check blob stores' "
                    + "will report it: {}", blobRef, e.getMessage());
        }
    }

    /** Deletes the blobs whose grace period is over. */
    public Purged purge() {
        forgetDeletedBlobStores();

        long blobs = 0;
        long bytes = 0;
        long failed = 0;
        Set<String> skippedStores = new HashSet<>();
        String position = "";
        while (true) {
            if (Thread.interrupted()) {
                throw new CancellationException("Interrupted after deleting " + blobs + " blob(s)");
            }
            Batch batch = purgeBatch(position, skippedStores);
            blobs += batch.blobs;
            bytes += batch.bytes;
            failed += batch.failed;
            if (batch.last == null) {
                return new Purged(blobs, bytes, failed);
            }
            position = batch.last;
        }
    }

    private static final class Batch {
        private long blobs;
        private long bytes;
        private long failed;
        private String last;
    }

    private Batch purgeBatch(String after, Set<String> skippedStores) {
        return transaction.execute(status -> {
            var batch = new Batch();
            List<Entry> due = jdbc.query("""
                            SELECT blob_ref, COALESCE(size, 0) FROM blob_deletions
                            WHERE marked_at <= now() - ? * INTERVAL '1 millisecond' AND blob_ref > ?
                            ORDER BY blob_ref LIMIT ? FOR UPDATE SKIP LOCKED
                            """,
                    (rs, number) -> new Entry(rs.getString(1), rs.getLong(2)),
                    properties.deletionGracePeriod().toMillis(), after, BATCH);
            if (due.isEmpty()) {
                return batch;
            }
            batch.last = due.getLast().blobRef();

            // Not before now: until the entries were locked, they could be renewed.
            Set<String> used = usedAmong(due);
            Set<String> done = new HashSet<>(used);
            for (Entry entry : due) {
                if (used.contains(entry.blobRef())) {
                    continue;
                }
                if (delete(entry.blobRef(), skippedStores)) {
                    batch.blobs++;
                    batch.bytes += entry.size();
                    done.add(entry.blobRef());
                } else {
                    batch.failed++;
                }
            }
            jdbc.update("DELETE FROM blob_deletions WHERE blob_ref = ANY (?)", (Object) done.toArray(String[]::new));
            return batch;
        });
    }

    private Set<String> usedAmong(List<Entry> entries) {
        String[] blobRefs = entries.stream().map(Entry::blobRef).toArray(String[]::new);
        return new HashSet<>(jdbc.queryForList(
                "SELECT DISTINCT blob_ref FROM assets WHERE blob_ref = ANY (?)", String.class, (Object) blobRefs));
    }

    /** @param skippedStores those that have reported an error in this run; there may be many blobs in them */
    private boolean delete(String blobRef, Set<String> skippedStores) {
        BlobRef ref = BlobRef.parse(blobRef);
        if (skippedStores.contains(ref.blobStoreName())) {
            return false;
        }
        try {
            BlobStore blobStore = blobStores.get(ref.blobStoreName());
            blobStore.delete(ref);
            return true;
        } catch (RuntimeException e) {
            log.warn("Could not delete {}, leaving blob store '{}' alone until the next run: {}",
                    blobRef, ref.blobStoreName(), e.getMessage());
            skippedStores.add(ref.blobStoreName());
            return false;
        }
    }

    /** Whoever removes a blob store from the configuration keeps its files. */
    private void forgetDeletedBlobStores() {
        int forgotten = jdbc.update("""
                DELETE FROM blob_deletions d
                WHERE NOT EXISTS (SELECT 1 FROM blob_stores s WHERE s.name = split_part(d.blob_ref, '@', 1))
                """);
        if (forgotten > 0) {
            log.info("{} blob(s) to be deleted are in blob stores that no longer exist here; their files stay",
                    forgotten);
        }
    }

    /** What is noted and not deleted yet, by blob store. */
    public Map<String, Waiting> waiting() {
        Map<String, Waiting> waiting = new HashMap<>();
        jdbc.query("""
                SELECT split_part(blob_ref, '@', 1), COUNT(*), COALESCE(SUM(size), 0)
                FROM blob_deletions GROUP BY 1
                """,
                rs -> {
                    waiting.put(rs.getString(1), new Waiting(rs.getLong(2), rs.getLong(3)));
                });
        return waiting;
    }
}
