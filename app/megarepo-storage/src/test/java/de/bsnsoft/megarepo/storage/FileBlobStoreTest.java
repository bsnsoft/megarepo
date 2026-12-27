package de.bsnsoft.megarepo.storage;

import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.storage.file.FileBlobStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileBlobStoreTest {

    @TempDir
    Path tempDir;

    private FileBlobStore store;

    @BeforeEach
    void setUp() {
        store = new FileBlobStore("test-store");
        store.init(Map.of("path", tempDir.toString()));
    }

    @Test
    void testStoreThenGet() throws IOException, NoSuchAlgorithmException {
        byte[] data = "Hello, World!".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = Map.of("Content-Type", "text/plain");

        BlobRef ref = store.store(new ByteArrayInputStream(data), headers);
        assertNotNull(ref);
        assertEquals("test-store", ref.blobStoreName());

        Optional<Blob> result = store.get(ref);
        assertTrue(result.isPresent());

        try (Blob blob = result.get()) {
            byte[] content = blob.inputStream().readAllBytes();
            assertArrayEquals(data, content);

            // Verify checksums
            HexFormat hex = HexFormat.of();
            assertEquals(hex.formatHex(MessageDigest.getInstance("SHA-256").digest(data)),
                    blob.properties().checksums().get("sha256"));
            assertEquals(data.length, blob.properties().size());
            assertEquals("text/plain", blob.properties().contentType());
        }
    }

    @Test
    void testStoreThenExists() {
        byte[] data = "test data".getBytes(StandardCharsets.UTF_8);
        BlobRef ref = store.store(new ByteArrayInputStream(data), Map.of());

        assertTrue(store.exists(ref));
    }

    @Test
    void testDeleteThenExists() {
        byte[] data = "test data".getBytes(StandardCharsets.UTF_8);
        BlobRef ref = store.store(new ByteArrayInputStream(data), Map.of());

        assertTrue(store.exists(ref));
        assertTrue(store.delete(ref));
        assertFalse(store.exists(ref));
    }

    @Test
    void testGetNonExistent() {
        BlobRef ref = new BlobRef("test-store", "vol-00/chap-000/nonexistent");
        Optional<Blob> result = store.get(ref);
        assertFalse(result.isPresent());
    }

    @Test
    void testDeleteNonExistent() {
        BlobRef ref = new BlobRef("test-store", "vol-00/chap-000/nonexistent");
        assertFalse(store.delete(ref));
    }

    @Test
    void testDefaultContentType() throws IOException {
        byte[] data = "no content type".getBytes(StandardCharsets.UTF_8);
        BlobRef ref = store.store(new ByteArrayInputStream(data), Map.of());

        try (Blob blob = store.get(ref).orElseThrow()) {
            assertEquals("application/octet-stream", blob.properties().contentType());
        }
    }

    @Test
    void transferThatBreaksOff_leavesNothingBehind() throws IOException {
        InputStream broken = new SequenceInputStream(new ByteArrayInputStream(new byte[100_000]), new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset");
            }
        });

        assertThrows(UncheckedIOException.class, () -> store.store(broken, Map.of()));

        try (Stream<Path> files = Files.walk(tempDir)) {
            assertEquals(List.of(), files.filter(Files::isRegularFile).toList());
        }
    }

    @Test
    void blobThatExistsButCannotBeRead_isAnErrorAndNotMissing() throws IOException {
        BlobRef ref = store.store(new ByteArrayInputStream("data".getBytes(StandardCharsets.UTF_8)), Map.of());
        Files.delete(tempDir.resolve("content").resolve(ref.blobId() + ".properties"));

        assertThrows(UncheckedIOException.class, () -> store.get(ref));
    }

    /** What stands behind "a blob that is there is complete": the file gets its name last. */
    @Test
    void blobIsNotThereWhileItIsBeingWritten() {
        List<String> during = new ArrayList<>();

        store.write(out -> {
            out.write(new byte[100_000]);
            during.addAll(fileNames());
        }, "text/plain");

        assertEquals(1, during.size());
        assertTrue(during.getFirst().endsWith(".bytes.tmp"), during.getFirst());
        assertEquals(2, fileNames().size());
    }

    @Test
    void blobsOfEarlierVersionsAreFound() throws IOException {
        String id = "vol-00/chap-001/0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";
        Path file = tempDir.resolve("content").resolve(id + ".bytes");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "old");
        Files.writeString(tempDir.resolve("content").resolve(id + ".properties"), """
                {"size":3,"contentType":"text/plain","checksums":{"md5":"x"},"createdAt":"2025-06-01T10:00:00Z",
                 "headers":{"Content-Type":"text/plain"}}""");
        Files.writeString(tempDir.resolve("metadata.properties"), "{\"blobCount\":1,\"totalSize\":3}");

        var restarted = new FileBlobStore("test-store");
        restarted.init(Map.of("path", tempDir.toString()));

        try (Blob blob = restarted.get(new BlobRef("test-store", id)).orElseThrow()) {
            assertEquals("old", new String(blob.inputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
        var found = new Findings(false);
        restarted.visit(found);
        assertEquals(List.of(id), found.blobs);
        assertEquals(List.of(), found.foreign);
    }

    @Test
    void newBlobsKeepTheLayout() {
        BlobRef ref = store.store(new ByteArrayInputStream(new byte[1]), Map.of());

        assertTrue(ref.blobId().matches("vol-\\d{2,3}/chap-\\d{3}/[0-9a-f-]{36}"), ref.blobId());
    }

    /** One directory for each blob would double the number of files, and the time to write one. */
    @Test
    void blobsShareDirectories() {
        Set<String> chapters = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            String id = store.store(new ByteArrayInputStream(new byte[1]), Map.of()).blobId();
            chapters.add(id.substring(0, id.lastIndexOf('/')));
        }

        assertEquals(1, chapters.size());
    }

    /** Somebody may tidy up empty directories, or a volume may be mounted late. */
    @Test
    void directoryThatWasDeletedMeanwhileIsCreatedAgain() throws IOException {
        BlobRef first = store.store(new ByteArrayInputStream(new byte[1]), Map.of());
        store.delete(first);
        Files.delete(tempDir.resolve("content").resolve(first.blobId()).getParent());

        assertTrue(store.exists(store.store(new ByteArrayInputStream(new byte[1]), Map.of())));
    }

    @Test
    void deleteFinishesWhatAnEarlierAttemptHasBegun() throws IOException {
        BlobRef ref = store.store(new ByteArrayInputStream(new byte[1]), Map.of());
        Files.delete(tempDir.resolve("content").resolve(ref.blobId() + ".bytes"));

        assertFalse(store.delete(ref));

        assertEquals(List.of(), fileNames());
    }

    @Test
    void deleteFailsIfTheStoreIsNotThere() throws IOException {
        BlobRef ref = new BlobRef("test-store", "vol-00/chap-000/nonexistent");
        Files.delete(tempDir.resolve("content"));

        assertThrows(UncheckedIOException.class, () -> store.delete(ref),
                "an unmounted volume must not look like a blob that is gone");
    }

    @Test
    void visitTellsBlobsFromRemainsAndFromForeignFiles() throws IOException {
        BlobRef blob = store.store(new ByteArrayInputStream(new byte[42]), Map.of());
        Path chapter = tempDir.resolve("content").resolve(blob.blobId()).getParent();
        String uuid = "0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";
        String other = "1b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";
        Files.createFile(chapter.resolve(uuid + ".bytes.tmp"));
        Files.createFile(chapter.resolve(other + ".properties"));
        Files.createFile(chapter.resolve("notes.txt"));
        Files.createFile(chapter.resolve(uuid + ".bytes.bak"));
        Files.createFile(tempDir.resolve("content").resolve(uuid + ".bytes"));
        Files.createDirectories(tempDir.resolve("content/other-tool/chap-000"));
        Files.createFile(tempDir.resolve("content/other-tool/chap-000").resolve(uuid + ".bytes"));

        var found = new Findings(false);
        store.visit(found);

        String name = tempDir.resolve("content").relativize(chapter) + "/";
        assertEquals(List.of(blob.blobId()), found.blobs);
        assertEquals(42, found.size);
        assertEquals(Set.of(name + uuid + ".bytes.tmp", name + other + ".properties"), Set.copyOf(found.remains));
        assertEquals(
                Set.of(name + "notes.txt", name + uuid + ".bytes.bak", uuid + ".bytes",
                        "other-tool/chap-000/" + uuid + ".bytes"),
                Set.copyOf(found.foreign));

        store.visit(new Findings(true));
        assertEquals(6, fileNames().size(), "only the remains are gone");
    }

    @Test
    void everyInstallationLeavesANote() {
        assertEquals(Set.of("one"), store.register("one"));
        assertEquals(Set.of("one"), store.register("one"));
        assertEquals(Set.of("one", "two"), store.register("two"));

        var found = new Findings(false);
        store.visit(found);
        assertEquals(List.of(), found.foreign);
    }

    private List<String> fileNames() {
        try (Stream<Path> files = Files.walk(tempDir)) {
            return files.filter(Files::isRegularFile).map(Path::toString).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final class Findings implements BlobStoreVisitor {

        private final boolean deleteRemains;
        private final List<String> blobs = new ArrayList<>();
        private final List<String> remains = new ArrayList<>();
        private final List<String> foreign = new ArrayList<>();
        private long size;

        Findings(boolean deleteRemains) {
            this.deleteRemains = deleteRemains;
        }

        @Override
        public void blob(String blobId, long size, Instant writtenAt) {
            blobs.add(blobId);
            this.size += size;
        }

        @Override
        public boolean remains(String name, long size, Instant writtenAt) {
            remains.add(name);
            return deleteRemains;
        }

        @Override
        public void foreign(String name, long size) {
            foreign.add(name);
        }
    }
}
