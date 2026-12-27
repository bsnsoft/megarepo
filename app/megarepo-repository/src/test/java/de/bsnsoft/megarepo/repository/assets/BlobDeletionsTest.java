package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.repository.assets.BlobDeletions.Purged;
import de.bsnsoft.megarepo.repository.assets.BlobDeletions.Waiting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BlobDeletionsTest extends AssetDatabaseTest {

    @Test
    @DisplayName("a blob is deleted when the grace period is over, and not before")
    void gracePeriod() {
        store.store(upload("old", "old"));
        store.store(upload("recent", "recent!"));
        String old = asset("old").getBlobRef();
        String recent = asset("recent").getBlobRef();
        store.delete(repo.id(), "old");
        store.delete(repo.id(), "recent");
        jdbc.update("UPDATE blob_deletions SET marked_at = now() - INTERVAL '24 hours' WHERE blob_ref = ?", old);
        jdbc.update("UPDATE blob_deletions SET marked_at = now() - INTERVAL '23 hours' WHERE blob_ref = ?", recent);
        assertThat(deletions.waiting()).isEqualTo(Map.of("default", new Waiting(2, 10)));

        assertThat(deletions.purge()).isEqualTo(new Purged(1, 3, 0));

        assertThat(storedBlobs()).containsExactly(recent);
        assertThat(marked()).containsExactly(recent);
    }

    @Test
    @DisplayName("a download that is running gets its file to the end")
    void runningDownload() throws IOException {
        byte[] content = new byte[5_000_000];
        store.store(upload("big", out -> out.write(content)));

        try (InputStream download = store.open(asset("big")).orElseThrow().inputStream()) {
            download.readNBytes(1000);
            store.delete(repo.id(), "big");
            assertThat(deletions(Duration.ZERO).purge().blobs()).isEqualTo(1);

            assertThat(download.readAllBytes()).hasSize(content.length - 1000);
        }
        assertThat(storedBlobs()).isEmpty();
    }

    /** Docker does this: a layer mounted into another image is a second row with the same blob. */
    @Test
    @DisplayName("a blob that another asset uses stays, also if that asset is in another repository")
    void sharedBlob() {
        store.store(upload("a", "shared"));
        var other = repository("other", RepositoryType.HOSTED, "ALLOW");
        jdbc.update("INSERT INTO assets (repository_id, format, path, blob_ref) VALUES (?, 'raw', 'b', ?)",
                other.id(), asset("a").getBlobRef());

        store.delete(repo.id(), "a");
        assertThat(deletions(Duration.ZERO).purge()).isEqualTo(new Purged(0, 0, 0));
        assertThat(storedBlobs()).hasSize(1);
        assertThat(marked()).as("forgotten until the other asset goes").isEmpty();

        store.delete(other.id(), "b");
        assertThat(deletions(Duration.ZERO).purge().blobs()).isEqualTo(1);
        assertThat(storedBlobs()).isEmpty();
    }

    @Test
    @DisplayName("the grace period starts again when another asset with the same blob goes")
    void secondDeletion() {
        store.store(upload("a", "shared"));
        jdbc.update("INSERT INTO assets (repository_id, format, path, blob_ref) VALUES (?, 'raw', 'b', ?)",
                repo.id(), asset("a").getBlobRef());
        store.delete(repo.id(), "a");
        jdbc.update("UPDATE blob_deletions SET marked_at = now() - INTERVAL '2 days'");

        store.delete(repo.id(), "b");

        assertThat(deletions.purge().blobs()).isZero();
    }

    @Test
    @DisplayName("a deleted repository gives its space back")
    void deletedRepository() {
        IntStream.range(0, 120).forEach(i -> store.store(upload("file-" + i, "content " + i)));
        assertThat(storedBlobs()).hasSize(120);

        repositories.deleteById(repo.id());

        assertThat(marked()).hasSize(120);
        assertThat(deletions(Duration.ZERO).purge().blobs()).isEqualTo(120);
        assertThat(files("")).isEmpty();
    }

    @Test
    @DisplayName("if the transaction is rolled back, nothing is marked")
    void rollback() {
        store.store(upload("a", "x"));

        assertThatThrownBy(() -> store.inTransaction(List.of(), rows -> {
            rows.delete("path = ?", "a");
            throw new IllegalStateException("rolled back");
        })).hasMessage("rolled back");

        assertThat(marked()).isEmpty();
        assertThat(contentOf("a")).isEqualTo("x");
    }

    @Test
    @DisplayName("a blob store that reports an error keeps its entries, and the others are cleaned up")
    void brokenBlobStore() throws IOException {
        store.store(upload("a", "x"));
        store.store(upload("b", "y"));
        blobStores.create("broken", BlobStoreType.FILE, Map.of("path", blobDirectory.resolve("broken").toString()));
        Files.delete(blobDirectory.resolve("broken/content"));
        jdbc.update("INSERT INTO blob_stores (name, type) VALUES ('broken', 'File'), ('not-started', 'File')");
        jdbc.update("INSERT INTO blob_deletions (blob_ref) VALUES ('broken@1'), ('broken@2'), ('not-started@1')");
        store.deleteAll(repo.id());

        assertThat(deletions(Duration.ZERO).purge()).isEqualTo(new Purged(2, 2, 3));

        assertThat(marked()).containsExactly("broken@1", "broken@2", "not-started@1");
        assertThat(storedBlobs()).isEmpty();
    }

    @Test
    @DisplayName("the files of a blob store that was removed from the configuration are left alone")
    void removedBlobStore() {
        jdbc.update("INSERT INTO blob_deletions (blob_ref) VALUES ('removed@1')");

        assertThat(deletions(Duration.ZERO).purge()).isEqualTo(new Purged(0, 0, 0));

        assertThat(marked()).isEmpty();
    }

    @Test
    @DisplayName("an interrupted run stops")
    void interrupted() {
        Thread.currentThread().interrupt();

        assertThatThrownBy(deletions::purge).isInstanceOf(CancellationException.class);
    }
}
