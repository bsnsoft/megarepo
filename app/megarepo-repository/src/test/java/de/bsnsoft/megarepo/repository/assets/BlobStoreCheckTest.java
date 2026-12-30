package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BlobStoreCheckTest extends AssetDatabaseTest {

    @TempDir
    private Path temporaryDirectory;

    private static final String UUID = "0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";

    private Path content() {
        return blobDirectory.resolve("content");
    }

    private BlobStoreCheck check(boolean removeOrphanedFiles) {
        return new BlobStoreCheck(jdbc, blobStores, deletions, instanceSecrets,
                new StorageProperties(GRACE_PERIOD, removeOrphanedFiles), new TemporaryFiles(temporaryDirectory));
    }

    private BlobStoreReport run(boolean removeOrphanedFiles) {
        var check = check(removeOrphanedFiles);
        check.run();
        return check.findings().getFirst().report();
    }

    /** What an earlier version left behind when it replaced an artifact. */
    private String orphan(String content) {
        return blobStores.get("default").write(BlobContent.of(content.getBytes()), "text/plain").ref().toExternalForm();
    }

    /** Makes every file look as if it had been written that long ago. */
    private void age(Duration age) throws IOException {
        try (Stream<Path> files = Files.walk(content())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(age)));
            }
        }
    }

    @Test
    @DisplayName("files no artifact uses are counted and not deleted")
    void reportsOrphans() throws IOException {
        store.store(upload("used", "used"));
        store.store(upload("deleted", "deleted"));
        store.delete(repo.id(), "deleted");
        String small = orphan("1");
        String large = orphan("12345");
        age(Duration.ofDays(2));
        orphan("just written");

        BlobStoreReport report = run(false);

        assertThat(report.blobs()).isEqualTo(5);
        assertThat(report.bytes()).isEqualTo(4 + 7 + 1 + 5 + 12);
        assertThat(report.orphanedBlobs()).isEqualTo(2);
        assertThat(report.orphanedBytes()).isEqualTo(6);
        assertThat(report.orphanedExamples())
                .containsExactly(BlobRef.parse(large).blobId(), BlobRef.parse(small).blobId());
        assertThat(report.orphanedBlobsRemoved()).isFalse();
        assertThat(report.removalPreventedBy()).isNull();
        assertThat(report.assetsWithoutContent()).isZero();
        assertThat(marked()).as("only the deleted artifact").hasSize(1);
        assertThat(check(false).findings().getFirst().waiting().blobs()).isEqualTo(1);
        assertThat(storedBlobs()).hasSize(5);
    }

    @Test
    @DisplayName("if the operator wants it, they are deleted after the grace period")
    void removesOrphans() throws IOException {
        store.store(upload("used", "used"));
        String orphan = orphan("orphan");
        age(Duration.ofDays(2));

        assertThat(run(true).orphanedBlobsRemoved()).isTrue();

        assertThat(marked()).containsExactly(orphan);
        assertThat(deletions.purge().blobs()).as("the grace period starts now").isZero();
        assertThat(run(true).orphanedBlobs()).as("already noted").isZero();
        assertConsistent();
        assertThat(contentOf("used")).isEqualTo("used");
    }

    @Test
    @DisplayName("a file that becomes an artifact after all is not deleted")
    void orphanThatIsUsedLater() throws IOException {
        store.store(upload("used", "used"));
        String orphan = orphan("late");
        age(Duration.ofDays(2));
        run(true);
        jdbc.update("INSERT INTO assets (repository_id, format, path, blob_ref) VALUES (?, 'raw', 'late', ?)",
                repo.id(), orphan);

        deletions(Duration.ZERO).purge();

        assertThat(contentOf("late")).isEqualTo("late");
    }

    /** Both would find the files of the other one, which belong to no artifact of theirs. */
    @Test
    @DisplayName("nothing is deleted from a blob store that another installation uses")
    void sharedWithAnotherInstallation() throws IOException {
        store.store(upload("used", "used"));
        orphan("belongs to somebody else");
        age(Duration.ofDays(2));
        blobStores.get("default").register("another-installation");

        BlobStoreReport report = run(true);

        assertThat(report.orphanedBlobs()).isEqualTo(1);
        assertThat(report.orphanedBlobsRemoved()).isFalse();
        assertThat(report.removalPreventedBy()).startsWith("Another MegaRepo installation");
        assertThat(marked()).isEmpty();
    }

    @Test
    @DisplayName("nothing is deleted if the database knows none of the files")
    void newDatabase() throws IOException {
        orphan("belongs to the lost database");
        age(Duration.ofDays(2));

        assertThat(run(true).removalPreventedBy()).startsWith("None of the files belongs to an artifact");

        assertThat(marked()).isEmpty();
    }

    @Test
    @DisplayName("two blob stores in the same directory do not take the files of each other for orphans")
    void sameDirectoryUnderTwoNames() throws IOException {
        blobStores.create("alias", BlobStoreType.FILE, Map.of("path", blobDirectory.toString()));
        jdbc.update("INSERT INTO blob_stores (name, type) VALUES ('alias', 'File')");
        store.store(upload("used", "used"));
        age(Duration.ofDays(2));

        check(true).run();

        assertThat(check(true).findings()).hasSize(2)
                .allSatisfy(finding -> assertThat(finding.report().orphanedBlobs()).isZero());
        assertThat(marked()).isEmpty();
    }

    @Test
    @DisplayName("files MegaRepo has not written are never touched")
    void foreignFiles() throws IOException {
        store.store(upload("used", "used"));
        Files.createDirectories(content().resolve("vol-00/chap-000"));
        Files.writeString(content().resolve("vol-00/chap-000/backup.tar"), "foreign");
        Files.writeString(content().resolve(UUID + ".bytes"), "wrong place");
        age(Duration.ofDays(400));

        BlobStoreReport report = run(true);
        deletions(Duration.ZERO).purge();

        assertThat(report.foreignFiles()).isEqualTo(2);
        assertThat(report.foreignBytes()).isEqualTo(18);
        assertThat(report.foreignExamples())
                .containsExactlyInAnyOrder("vol-00/chap-000/backup.tar", UUID + ".bytes");
        assertThat(content().resolve("vol-00/chap-000/backup.tar")).exists();
        assertThat(content().resolve(UUID + ".bytes")).exists();
    }

    @Test
    @DisplayName("what is left of transfers that broke off is removed, if it is old")
    void remains() throws IOException {
        store.store(upload("used", "used"));
        Path chapter = Files.createDirectories(content().resolve("vol-00/chap-000"));
        Files.writeString(chapter.resolve(UUID + ".bytes.tmp"), "half a file");
        age(Duration.ofDays(2));
        Path running = Files.writeString(chapter.resolve("1" + UUID.substring(1) + ".bytes.tmp"), "still running");

        BlobStoreReport report = run(false);

        assertThat(report.remainsRemoved()).isEqualTo(1);
        assertThat(report.remainsBytes()).isEqualTo(11);
        assertThat(files(".tmp")).containsExactly(content().relativize(running).toString());
        assertThat(contentOf("used")).isEqualTo("used");
    }

    @Test
    @DisplayName("artifacts without their file are counted")
    void missingContent() {
        store.store(upload("there", "x"));
        store.store(upload("lost", "x"));
        blobStores.get("default").delete(BlobRef.parse(asset("lost").getBlobRef()));

        assertThat(run(true).assetsWithoutContent()).isEqualTo(1);
    }

    @Test
    @DisplayName("a blob store that cannot be read is named, and the others are checked")
    void brokenBlobStore() throws IOException {
        store.store(upload("a", "x"));
        blobStores.create("broken", BlobStoreType.FILE, Map.of("path", blobDirectory.resolve("broken").toString()));
        jdbc.update("INSERT INTO blob_stores (name, type) VALUES ('broken', 'File')");
        Files.delete(blobDirectory.resolve("broken/content"));

        assertThatThrownBy(check(false)::run)
                .isInstanceOf(MegaRepoException.class)
                .hasMessageContaining("'broken'")
                .hasMessageNotContaining("'default'");

        assertThat(check(false).findings()).extracting(finding -> finding.checkedAt() != null)
                .containsExactlyElementsOf(List.of(false, true));
    }
}
