package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.repository.firewall.UploadBlockedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.CannotAcquireLockException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class AssetStoreTest extends AssetDatabaseTest {

    @Test
    @DisplayName("an upload ends up as a component, an asset with checksums, and a blob")
    void store() {
        FormatResponse response = store.store(upload("a.txt", "hello"));

        assertThat(response).isEqualTo(new CreatedResponse("a.txt", Map.of()));
        assertThat(contentOf("a.txt")).isEqualTo("hello");
        assertThat(asset("a.txt")).satisfies(asset -> {
            assertThat(asset.getComponentId()).isNotNull();
            assertThat(asset.getFormat()).isEqualTo("raw");
            assertThat(asset.getContentType()).isEqualTo("text/plain");
            assertThat(asset.getSize()).isEqualTo(5);
            assertThat(asset.getChecksumMd5()).isEqualTo("5d41402abc4b2a76b9719d911017c592");
            assertThat(asset.getChecksumSha1()).isEqualTo("aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d");
            assertThat(asset.getChecksumSha256()).startsWith("2cf24dba5fb0a30e26e83b2ac5b9e29e");
            assertThat(asset.getChecksumSha512()).startsWith("9b71d224bd62f3785d96d46ad3ea3d73");
            assertThat(asset.getCreatedBy()).isEqualTo("alice");
            assertThat(asset.getCreatedByIp()).isEqualTo("10.0.0.1");
        });
        assertConsistent();
    }

    @Test
    @DisplayName("a replaced file keeps its old content until the grace period is over")
    void replace() {
        store.store(upload("a.txt", "old"));
        UUID id = asset("a.txt").getId();
        String old = asset("a.txt").getBlobRef();

        store.store(upload("a.txt", "new"));

        assertThat(contentOf("a.txt")).isEqualTo("new");
        assertThat(asset("a.txt").getId()).isEqualTo(id);
        assertThat(marked()).containsExactly(old);
        assertThat(deletions.purge().blobs()).isZero();
        assertThat(storedBlobs()).contains(old);
        assertConsistent();
    }

    // ---- Refused ----

    @Test
    @DisplayName("a refused upload is read to the end and leaves no trace")
    void refusedByTheWritePolicy() {
        repo = repository("releases", RepositoryType.HOSTED, "ALLOW_ONCE");
        store.store(upload("a.txt", "first"));
        var read = new AtomicInteger();

        FormatResponse response = store.store(upload("a.txt", out -> {
            out.write(new byte[7]);
            read.addAndGet(7);
        }));

        assertThat(((ErrorResponseWithHeaders) response).message())
                .isEqualTo("Repository does not allow updating assets: releases (a.txt already exists)");
        assertThat(read).hasValue(7);
        assertThat(contentOf("a.txt")).isEqualTo("first");
        assertThat(marked()).isEmpty();
        assertThat(storedBlobs()).hasSize(1);
    }

    @Test
    @DisplayName("a read-only repository takes nothing, whatever the format says about replacing")
    void readOnly() {
        repo = repository("frozen", RepositoryType.HOSTED, "DENY");

        assertThat(store.store(upload("a.txt", "x").replace(ReplaceRule.ALWAYS)))
                .extracting(response -> ((ErrorResponseWithHeaders) response).message())
                .isEqualTo("Repository is read only: frozen");
        assertThat(storedBlobs()).isEmpty();
    }

    @Test
    @DisplayName("whoever may not edit publishes, but does not replace, unless the file changes by design")
    void refusedByThePermission() {
        repo = repo.withoutReplacing();
        assertThat(store.store(upload("a.txt", "first"))).isInstanceOf(CreatedResponse.class);

        var response = (ErrorResponseWithHeaders) store.store(upload("a.txt", "second"));

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.message()).contains("'files'", "'edit'", "a.txt already exists");
        assertThat(contentOf("a.txt")).isEqualTo("first");
        assertThat(storedBlobs()).hasSize(1);
        assertThat(store.store(upload("a.txt", "third").replace(ReplaceRule.ALWAYS))).isInstanceOf(CreatedResponse.class);
    }

    /** The check before the transfer has passed; the one in the transaction has to find it. */
    @Test
    @DisplayName("of two uploads that overlap, the one that finishes second is refused and creates nothing")
    void overtaken() {
        repo = repository("releases", RepositoryType.HOSTED, "ALLOW_ONCE");
        AssetUpload slow = upload("a.txt", out -> {
            store.store(upload("a.txt", "fast"));
            out.write("slow".getBytes(StandardCharsets.UTF_8));
        }).component(new ComponentCoordinates("group", "slow", "1", Map.of()));

        assertThat(store.store(slow)).isInstanceOf(ErrorResponseWithHeaders.class);

        assertThat(contentOf("a.txt")).isEqualTo("fast");
        assertThat(jdbc.queryForList("SELECT name FROM components", String.class)).containsExactly("a.txt");
        assertThat(storedBlobs()).hasSize(1);
        assertThat(marked()).isEmpty();
    }

    /** The caller has asked a group and may not know its member. That holds for both decisions. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("a refusal names the group instead of its member, also if another upload was faster")
    void refusalThroughAGroup(boolean onceByPolicy) {
        repo = repository("secret-releases", RepositoryType.HOSTED, onceByPolicy ? "ALLOW_ONCE" : "ALLOW")
                .hiddenBehind("all-releases");
        repo = onceByPolicy ? repo : repo.withoutReplacing();
        AssetUpload overtaken = upload("a.txt", out -> {
            store.store(upload("a.txt", "fast"));
            out.write("slow".getBytes(StandardCharsets.UTF_8));
        });

        for (AssetUpload refused : List.of(overtaken, upload("a.txt", "late"))) {
            var response = (ErrorResponseWithHeaders) store.store(refused);

            assertThat(response.statusCode()).isEqualTo(onceByPolicy ? 400 : 403);
            assertThat(response.message() + response.body())
                    .contains("all-releases", "a.txt already exists")
                    .doesNotContain("secret");
        }
        assertThat(contentOf("a.txt")).isEqualTo("fast");
    }

    @Test
    @DisplayName("the firewall is asked before the content is transferred")
    void blockedByTheFirewall() {
        doThrow(mock(UploadBlockedException.class)).when(firewall).check(any(), any(), any(), any());
        var read = new AtomicInteger();

        assertThatThrownBy(() -> store.store(upload("a.txt", out -> read.incrementAndGet())))
                .isInstanceOf(UploadBlockedException.class);

        assertThat(read).hasValue(0);
        assertThat(storedBlobs()).isEmpty();
    }

    @Test
    @DisplayName("a file the firewall knows by its digest is judged when that is known, and then removed")
    void blockedByItsDigest() {
        doAnswer(call -> {
            assertThat(call.<Supplier<String>>getArgument(3).get()).startsWith("2cf24dba5fb0a30e26e83b2ac5b9e29e");
            throw mock(UploadBlockedException.class);
        }).when(firewall).check(any(), any(), any(), any());

        assertThatThrownBy(() -> store.store(upload("a.txt", "hello").identifiedByDigest()))
                .isInstanceOf(UploadBlockedException.class);

        assertThat(storedBlobs()).isEmpty();
        assertThat(assets.count()).isZero();
    }

    // ---- At the same time ----

    @ParameterizedTest
    @ValueSource(strings = {"ALLOW", "ALLOW_ONCE", "ALLOW without the permission to edit"})
    @DisplayName("50 simultaneous uploads of one file end with one complete state")
    void sameFileAtOnce(String allowed) {
        repo = repository("contested", RepositoryType.HOSTED, allowed.split(" ")[0]);
        if (allowed.contains("without")) {
            repo = repo.withoutReplacing();
        }
        int uploads = 50;
        var start = new CountDownLatch(uploads);
        List<CompletableFuture<FormatResponse>> responses = new ArrayList<>();
        try (var threads = Executors.newFixedThreadPool(uploads)) {
            for (int i = 0; i < uploads; i++) {
                String content = "content of upload " + i + " ".repeat(i * 100);
                responses.add(CompletableFuture.supplyAsync(() -> store.store(upload("a.txt", out -> {
                    start.countDown();
                    awaitQuietly(start);
                    out.write(content.getBytes(StandardCharsets.UTF_8));
                })), threads));
            }
        }

        long created = responses.stream().map(CompletableFuture::join).filter(CreatedResponse.class::isInstance).count();
        assertThat(created).isEqualTo(allowed.equals("ALLOW") ? uploads : 1);
        String content = contentOf("a.txt");
        assertThat(content).startsWith("content of upload ");
        assertThat(asset("a.txt").getSize()).isEqualTo(content.length());
        assertThat(asset("a.txt").getChecksumSha256()).isEqualTo(sha256(content));
        assertThat(assets.count()).isEqualTo(1);
        assertThat(marked()).hasSize((int) created - 1);
        assertConsistent();
    }

    /** The wheels of a release are requested together. PostgreSQL calls two rows without a namespace different. */
    @ParameterizedTest(name = "namespace {0}")
    @NullSource
    @ValueSource(strings = "com.example")
    @DisplayName("files of a new version that arrive together get one component, with and without a namespace")
    void sameNewComponentAtOnce(String namespace) {
        int uploads = 20;
        try (var threads = Executors.newFixedThreadPool(uploads)) {
            for (int round = 0; round < 10; round++) {
                var coordinates = new ComponentCoordinates(namespace, "numpy", "1.0." + round, Map.of());
                var start = new CountDownLatch(uploads);
                List<CompletableFuture<?>> clients = new ArrayList<>();
                for (int i = 0; i < uploads; i++) {
                    String path = "file-" + round + "-" + i;
                    clients.add(CompletableFuture.runAsync(() -> store.record(upload(path, out -> {
                        start.countDown();
                        awaitQuietly(start);
                    }).component(coordinates)), threads));
                }
                clients.forEach(CompletableFuture::join);
            }
        }

        assertThat(jdbc.queryForList(
                        "SELECT count(*) FROM assets JOIN components c ON c.id = component_id GROUP BY c.id",
                        Integer.class))
                .hasSize(10).containsOnly(uploads);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM components", Integer.class)).isEqualTo(10);
    }

    @Test
    @DisplayName("files of one component can be uploaded and the component deleted at the same time")
    void uploadAgainstDelete() {
        List<CompletableFuture<?>> clients = new ArrayList<>();
        var coordinates = new ComponentCoordinates("group", "lib", "1", Map.of());
        try (var threads = Executors.newFixedThreadPool(8)) {
            for (int client = 0; client < 6; client++) {
                String path = "lib-" + client;
                clients.add(CompletableFuture.runAsync(() -> {
                    for (int round = 0; round < 40; round++) {
                        assertThat(store.store(upload(path, "round " + round).component(coordinates)
                                .attributes(attributes -> attributes))).isInstanceOf(CreatedResponse.class);
                    }
                }, threads));
            }
            clients.add(CompletableFuture.runAsync(() -> {
                for (int round = 0; round < 60; round++) {
                    jdbc.queryForList("SELECT id FROM components", UUID.class).forEach(store::deleteComponent);
                }
            }, threads));
        }

        assertThat(clients).allSatisfy(client -> assertThat(client).isCompleted());
        assertConsistent();
    }

    // ---- When something fails ----

    @Test
    @DisplayName("a transfer that breaks off changes nothing")
    void brokenTransfer() {
        store.store(upload("a.txt", "old"));

        assertThatThrownBy(() -> store.store(upload("a.txt", out -> {
            out.write(new byte[100_000]);
            throw new IOException("connection reset");
        }))).isInstanceOf(UncheckedIOException.class);

        assertThat(contentOf("a.txt")).isEqualTo("old");
        assertThat(marked()).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("if the transaction fails before the commit, the new blob goes at once")
    void failedTransaction() {
        store.store(upload("a.txt", "old"));

        assertThatThrownBy(() -> store.store(List.of(upload("a.txt", "new")), components -> {
            throw new IllegalStateException("tags");
        })).hasMessage("tags");

        assertThat(contentOf("a.txt")).isEqualTo("old");
        assertThat(storedBlobs()).hasSize(1);
        assertThat(marked()).isEmpty();
    }

    /**
     * When the connection breaks during the commit, nobody knows how it ended. Here it has failed,
     * and the store must not rely on either.
     */
    @Test
    @DisplayName("if the commit fails, the new blob is kept for a while, because an asset might have it")
    void failedCommit() {
        store.store(upload("a.txt", "old"));
        jdbc.execute("""
                CREATE FUNCTION refuse() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION 'commit refused'; END $$""");
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER refuse_update AFTER UPDATE ON assets
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refuse()""");
        try {
            assertThatThrownBy(() -> store.store(upload("a.txt", "new"))).hasStackTraceContaining("commit refused");
        } finally {
            jdbc.execute("DROP TRIGGER refuse_update ON assets");
            jdbc.execute("DROP FUNCTION refuse()");
        }

        assertThat(contentOf("a.txt")).isEqualTo("old");
        assertThat(storedBlobs()).hasSize(2);
        assertThat(marked()).hasSize(1).doesNotContain(asset("a.txt").getBlobRef());
        assertThat(deletions(Duration.ZERO).purge().blobs()).as("not within the hour").isZero();
        jdbc.update("UPDATE blob_deletions SET marked_at = now() - INTERVAL '1 second'");
        assertConsistent();
    }

    @Test
    @DisplayName("a transaction the database gives up in favour of another one is repeated")
    void repeatsAfterADeadlock() {
        var attempts = new AtomicInteger();

        FormatResponse response = store.store(List.of(upload("a.txt", "x")), components -> {
            if (attempts.incrementAndGet() < 3) {
                throw new CannotAcquireLockException("deadlock detected");
            }
        });

        assertThat(response).isInstanceOf(CreatedResponse.class);
        assertThat(contentOf("a.txt")).isEqualTo("x");
        assertConsistent();
    }

    // ---- Several files, attributes ----

    @Test
    @DisplayName("all files of an upload are stored, or none")
    void severalFiles() {
        repo = repository("packages", RepositoryType.HOSTED, "ALLOW_ONCE");
        store.store(upload("a.nuspec", "there already"));

        var both = upload("a.nupkg", "package").file("a.nuspec", "application/xml", BlobContent.of(new byte[1]));
        assertThat(store.store(both)).isInstanceOf(ErrorResponseWithHeaders.class);

        assertThat(assets.count()).isEqualTo(1);
        assertThat(storedBlobs()).hasSize(1);
    }

    @Test
    @DisplayName("the attributes of the component change together with the file")
    void attributes() {
        store.store(upload("a.txt", "1").attributes(attributes -> Map.of("description", "first", "licence", "MIT")));

        store.store(upload("a.txt", "2").attributes(attributes -> {
            var changed = new HashMap<>(attributes);
            changed.put("description", "second");
            return changed;
        }));

        assertThat(jdbc.queryForObject("SELECT attributes::text FROM components", String.class))
                .contains("\"description\": \"second\"", "\"licence\": \"MIT\"");
    }

    // ---- Content MegaRepo fetches or generates ----

    @Test
    @DisplayName("fetched content that has not changed keeps its blob, unless that is missing")
    void recordUnchangedContent() {
        repo = repository("proxy", RepositoryType.PROXY, "DENY");
        String first = store.record(upload("index", "content"));
        jdbc.update("UPDATE assets SET last_modified = now() - INTERVAL '1 day'");

        assertThat(store.record(upload("index", "content"))).isEqualTo(first);
        assertThat(asset("index").getLastModified()).isAfter(Instant.now().minusSeconds(60));
        assertThat(storedBlobs()).containsExactly(first);

        String second = store.record(upload("index", "other content"));
        assertThat(second).isNotEqualTo(first);
        assertThat(marked()).containsExactly(first);

        blobStores.get("default").delete(BlobRef.parse(second));
        assertThat(store.record(upload("index", "other content"))).isNotEqualTo(second);
        assertThat(contentOf("index")).isEqualTo("other content");
        assertConsistent();
    }

    /** The index page of a Python project names files that have been downloaded, and many that have not. */
    @Test
    @DisplayName("attributes are added to assets with and without content, and only where they are new")
    void describe() {
        repo = repository("proxy", RepositoryType.PROXY, "ALLOW");
        store.record(upload("fetched", "content"));
        store.describe(repo, "proxy", Map.of("fetched", Map.of("url", "a"), "known", Map.of("url", "b", "x", 1)));
        jdbc.update("UPDATE assets SET updated_at = now() - INTERVAL '1 day'");

        store.describe(repo, "proxy",
                Map.of("fetched", Map.of("url", "a"), "known", Map.of("url", "changed"), "new", Map.of("url", "c")));

        assertThat(contentOf("fetched")).isEqualTo("content");
        assertThat(asset("fetched").getAttributes()).isEqualTo(Map.of("url", "a"));
        assertThat(asset("fetched").getUpdatedAt()).as("left alone").isBefore(Instant.now().minusSeconds(3600));
        assertThat(asset("known").getAttributes()).isEqualTo(Map.of("url", "changed", "x", 1));
        assertThat(asset("new").getAttributes()).isEqualTo(Map.of("url", "c"));
        assertThat(asset("new").getBlobRef()).isNull();
        assertThat(store.serve(asset("new"))).isInstanceOf(NotFoundResponse.class);

        store.record(upload("new", "fetched now"));
        assertThat(asset("new").getAttributes()).isEqualTo(Map.of("url", "c"));
        assertThat(contentOf("new")).isEqualTo("fetched now");
        assertThat(marked()).isEmpty();
    }

    /** Docker asks for the content that is there already, and may not need what it has received. */
    @Test
    @DisplayName("content that no asset has after the transaction is deleted, whatever a format does with it")
    void unusedContent() {
        try (StagedBlob received = store.receive(repo, "text/plain", BlobContent.of(new byte[10]))) {
            assertThat(store.<String>inTransaction(List.of(received), rows -> received.blobRef())).isNotNull();
            assertThat(storedBlobs()).hasSize(1);
        }

        assertThat(storedBlobs()).isEmpty();
        assertThat(marked()).isEmpty();
    }

    // ---- Read and delete ----

    @Test
    @DisplayName("a download that has read the asset just before it was replaced gets the new content")
    void replacedWhileReading() throws IOException {
        store.store(upload("a.txt", "old"));
        var seen = asset("a.txt");
        store.store(upload("a.txt", "new"));
        deletions(Duration.ZERO).purge();

        var response = (ContentResponse) store.serve(seen);

        try (var content = response.content()) {
            assertThat(content.readAllBytes()).asString().isEqualTo("new");
        }
        assertThat(response.contentLength()).isEqualTo(3);
        assertThat(response.contentType()).isEqualTo("text/plain");
        assertThat(response.checksums()).containsOnlyKeys("md5", "sha1", "sha256", "sha512")
                .containsEntry("sha256", sha256("new"));
    }

    @Test
    @DisplayName("an asset whose content is missing is not found")
    void missingContent() {
        store.store(upload("a.txt", "x"));
        blobStores.get("default").delete(BlobRef.parse(asset("a.txt").getBlobRef()));

        assertThat(store.serve(asset("a.txt"))).isInstanceOf(NotFoundResponse.class);
    }

    @Test
    @DisplayName("every way of deleting marks the content")
    void delete() {
        for (String path : List.of("path", "id", "component", "image", "tag", "list", "seen", "repository")) {
            store.store(upload(path, path));
        }
        List<String> blobRefs = List.copyOf(storedBlobs());

        assertThat(store.delete(repo.id(), "path")).isTrue();
        assertThat(store.delete(repo.id(), "path")).isFalse();
        assertThat(store.delete(asset("id").getId())).isTrue();
        assertThat(store.deleteComponent(asset("component").getComponentId())).isTrue();
        assertThat(store.deleteComponent(asset("image").getComponentId(), List.of(asset("tag").getId()))).isTrue();
        assertThat(store.deleteAll(List.of(asset("list").getId()))).isEqualTo(1);
        var seen = asset("seen");
        store.store(upload("seen", "changed since"));
        assertThat(store.deleteUnchanged(List.of(seen))).isEmpty();
        assertThat(store.deleteUnchanged(List.of(asset("seen")))).hasSize(1);
        assertThat(assets.count()).isEqualTo(1);
        repositories.deleteById(repo.id());

        assertThat(assets.count()).isZero();
        assertThat(marked()).hasSize(9).containsAll(blobRefs);
        assertConsistent();
    }

    /** It would still be in the component list and in the search, and nobody could download it. */
    @Test
    @DisplayName("a component goes with its last file, and stays while it has another")
    void lastFileOfAComponent() {
        store.store(upload("lib.jar", "content"));
        var jar = asset("lib.jar");
        jdbc.update("""
                INSERT INTO assets (repository_id, component_id, format, path, last_modified, created_at, updated_at)
                VALUES (?, ?, 'raw', 'lib.pom', now(), now(), now())
                """, repo.id(), jar.getComponentId());

        assertThat(store.delete(repo.id(), "lib.jar")).isTrue();
        assertThat(components()).isEqualTo(1);
        assertThat(store.deleteUnchanged(List.of(asset("lib.pom")))).hasSize(1);
        assertThat(components()).isZero();

        store.store(upload("lib.jar", "content"));
        assertThat(components()).isEqualTo(1);
        assertThat(store.delete(asset("lib.jar").getId())).isTrue();
        assertThat(components()).isZero();
    }

    private int components() {
        return jdbc.queryForObject("SELECT count(*) FROM components", Integer.class);
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
