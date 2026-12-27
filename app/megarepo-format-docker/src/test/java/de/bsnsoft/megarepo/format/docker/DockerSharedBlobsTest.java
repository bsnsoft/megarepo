package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.repository.NegativeCacheJpaRepository;
import de.bsnsoft.megarepo.repository.AssetParts;
import de.bsnsoft.megarepo.repository.MissingBlobs;
import de.bsnsoft.megarepo.repository.MissingBlobs.MissingBlob;
import de.bsnsoft.megarepo.repository.proxy.CacheService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;

import java.io.ByteArrayInputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Tags share a manifest and images share layers. Deleting one of them must not hurt the others. */
class DockerSharedBlobsTest extends DockerRegistryTest {

    @Test
    @DisplayName("deleting a tag leaves the other tag of the same image pullable")
    void deleteOneOfTwoTags() {
        pushImage("app", "1.0", "config", "layer");
        pushImage("app", "latest", "config", "layer");

        assertThat(status(request("DELETE", "v2/app/manifests/latest"))).isEqualTo(202);

        assertThat(pull("app", "latest")).isNotEmpty();
        assertThat(pull("app", "1.0")).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("deleting a manifest by its digest takes its tags along, and only these")
    void deleteByDigest() {
        String digest = digest(json(pushImage("app", "1.0", "config", "layer")));
        pushImage("app", "latest", "config", "layer");
        pushImage("app", "2.0", "config", "other layer");

        assertThat(status(request("DELETE", "v2/app/manifests/" + digest))).isEqualTo(202);

        assertThat(status(request("GET", "v2/app/manifests/1.0"))).isEqualTo(404);
        assertThat(status(request("GET", "v2/app/manifests/latest"))).isEqualTo(404);
        assertThat(pull("app", "2.0")).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("deleting a mounted layer from one image leaves it in the other")
    void deleteMountedLayer() {
        pushImage("base", "1", "base config", "shared");
        pushBlob("app", bytes("app config"));
        String shared = digest(bytes("shared"));
        assertThat(status(request("POST", "v2/app/blobs/uploads/?mount=" + shared + "&from=base"))).isEqualTo(201);
        assertThat(asset("v2/app/blobs/" + shared).getBlobRef())
                .isEqualTo(asset("v2/base/blobs/" + shared).getBlobRef());
        pushManifest("app", "1", image(bytes("app config"), bytes("shared")));

        assertThat(status(request("DELETE", "v2/base/blobs/" + shared))).isEqualTo(202);

        assertThat(pull("app", "1")).isEmpty();
        assertThat(status(request("DELETE", "v2/app/blobs/" + shared))).isEqualTo(202);
        assertThat(status(request("GET", "v2/app/blobs/" + shared))).isEqualTo(404);
        assertConsistent();
    }

    /** The registry answers HEAD for layers of other images, so the client does not mount or upload them. */
    @Test
    @DisplayName("a layer found in another image becomes part of this one")
    void layerFoundInAnotherImage() {
        pushImage("base", "1", "base config", "shared");
        pushBlob("app", bytes("app config"));
        assertThat(pushBlob("app", bytes("shared"))).as("uploaded").isFalse();
        pushManifest("app", "1", image(bytes("app config"), bytes("shared")));

        request("DELETE", "v2/base/blobs/" + digest(bytes("shared")));

        assertThat(pull("app", "1")).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("the management API and the cache invalidation keep shared content, too")
    void deleteThroughTheManagementApi() {
        pushImage("app", "1.0", "config", "layer");
        pushImage("app", "latest", "config", "layer");
        assetStore.delete(asset("v2/app/manifests/latest").getId());
        blobDeletions.purge();
        assertThat(pull("app", "1.0")).isEmpty();

        new CacheService(assetRepository, mock(NegativeCacheJpaRepository.class), assetStore)
                .invalidateAsset(hosted, "v2/app/manifests/1.0");
        blobDeletions.purge();
        assertThat(pull("app", digest(manifestOf("config", "layer")))).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("pushing a tag again replaces what it pointed to, without leftovers")
    void moveTag() {
        String first = digest(json(pushImage("app", "latest", "config 1", "layer")));
        pushImage("app", "latest", "config 2", "layer");

        assertThat(request("HEAD", "v2/app/manifests/latest"))
                .extracting(response -> ((ContentResponse) response)
                        .headers().get("Docker-Content-Digest"))
                .isEqualTo(digest(manifestOf("config 2", "layer")));
        assertThat(pull("app", first)).as("still there by its digest").isEmpty();
        assertConsistent();
    }

    // ---- Damage done by earlier versions ----

    @Test
    @DisplayName("a manifest whose content is gone is served from a copy, and repaired by the next push")
    void damagedManifest() {
        pushImage("app", "1.0", "config", "layer");
        String digestPath = "v2/app/manifests/" + digest(manifestOf("config", "layer"));
        // Every push of a tag used to store a copy of its own.
        byte[] manifest = manifestOf("config", "layer");
        var copy = blobStores.get("default").store(new ByteArrayInputStream(manifest), Map.of());
        jdbc.update("UPDATE assets SET blob_ref = ? WHERE path = 'v2/app/manifests/1.0'", copy.toExternalForm());
        removeContent(digestPath);

        assertThat(pull("app", "1.0")).isEmpty();

        pushImage("app", "1.0", "config", "layer");
        assertConsistent();
    }

    @Test
    @DisplayName("a layer whose content is gone is reported as missing, so the client uploads it again")
    void damagedLayer() {
        pushImage("app", "1.0", "config", "layer");
        removeContent("v2/app/blobs/" + digest(bytes("layer")));

        assertThat(status(request("HEAD", "v2/app/blobs/" + digest(bytes("layer"))))).isEqualTo(404);
        assertThat(errorCode(pushManifest("app", "1.0", image(bytes("config"), bytes("layer")))))
                .isEqualTo("MANIFEST_BLOB_UNKNOWN");
        assertThat(status(request("POST",
                "v2/app/blobs/uploads/?mount=" + digest(bytes("layer")) + "&from=app"))).isEqualTo(202);

        pushImage("app", "1.0", "config", "layer");
        assertThat(pull("app", "1.0")).isEmpty();
    }

    @Test
    @DisplayName("the check for damage names the images that lack a layer or a platform, and nothing else")
    void findsIncompleteImages() {
        pushImage("app", "complete", "config", "layer");
        pushImage("app", "1.0", "config", "lost layer");
        byte[] platform = json(pushImage("multi", null, "config amd64", "layer amd64"));
        pushManifest("multi", "2.0", index(platform));
        jdbc.update("DELETE FROM assets WHERE path IN (?, ?)",
                "v2/app/blobs/" + digest(bytes("lost layer")), "v2/multi/manifests/" + digest(platform));
        @SuppressWarnings("unchecked")
        ObjectProvider<AssetParts> parts = mock(ObjectProvider.class);
        when(parts.stream()).thenReturn(Stream.of(new DockerImageParts(assets)));

        var damaged = new MissingBlobs(jdbc, blobStores, parts).find(hosted.id(), null).missing();

        assertThat(damaged).filteredOn(asset -> !asset.path().contains("sha256:"))
                .extracting(MissingBlob::path, MissingBlob::missingParts)
                .containsExactlyInAnyOrder(
                        tuple("v2/app/manifests/1.0", List.of(digest(bytes("lost layer")))),
                        tuple("v2/multi/manifests/2.0", List.of(digest(platform))));
        assertThat(damaged).as("the two tags and the manifests behind them").hasSize(4);
    }

    // ---- At the same time ----

    /**
     * The push has read the layer of the other image and is about to add its own row when that
     * image is deleted. Without the lock the delete finds no other row and removes the content.
     */
    @Test
    @DisplayName("a delete waits for a push that is about to share the blob")
    void deleteWaitsForTheMount() throws Exception {
        pushImage("base", "1", "base config", "shared");
        String shared = digest(bytes("shared"));
        var other = new DockerAssets(jdbc, assetStore, new DockerCoordinateExtractor());
        CompletableFuture<Boolean> delete;

        try (var connection = jdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            // What mountBlob does, stopped before its commit.
            execute(connection, "SELECT 1 FROM assets WHERE path = 'v2/base/blobs/" + shared + "' FOR KEY SHARE");
            execute(connection, "INSERT INTO assets (repository_id, format, path, blob_ref, checksum_sha256, size) "
                    + "SELECT repository_id, format, 'v2/app/blobs/" + shared + "', blob_ref, checksum_sha256, size "
                    + "FROM assets WHERE path = 'v2/base/blobs/" + shared + "'");
            delete = CompletableFuture.supplyAsync(() -> other.deleteBlob(hosted.id(), "base", shared));
            assertThat(delete).failsWithin(500, TimeUnit.MILLISECONDS);
            connection.commit();
        }

        assertThat(delete.get(10, TimeUnit.SECONDS)).isTrue();
        assertThat(content(request("GET", "v2/app/blobs/" + shared))).isEqualTo(bytes("shared"));
    }

    @Test
    @DisplayName("many clients push, mount and delete the same layers; what was accepted stays complete")
    void everythingAtOnce() {
        String shared = digest(bytes("shared"));
        List<CompletableFuture<List<String>>> clients = new ArrayList<>();
        for (int client = 0; client < 4; client++) {
            int number = client;
            clients.add(CompletableFuture.supplyAsync(() -> {
                List<String> broken = new ArrayList<>();
                for (int round = 0; round < 25; round++) {
                    String image = "app-" + number + "-" + round;
                    String config = "config " + image;
                    pushBlob(image, bytes(config));
                    int mounted = status(request("POST", "v2/" + image + "/blobs/uploads/?mount=" + shared + "&from=base"));
                    if (mounted != 201) {
                        pushBlob(image, bytes("shared"));
                    }
                    // A 400 is fine: the layer was deleted in between, and the client is told.
                    if (status(pushManifest(image, "1", image(bytes(config), bytes("shared")))) == 201) {
                        broken.addAll(pull(image, "1"));
                    }
                }
                return broken;
            }));
        }
        var deleter = CompletableFuture.runAsync(() -> {
            for (int round = 0; round < 100; round++) {
                pushBlob("base", bytes("shared"));
                request("DELETE", "v2/base/blobs/" + shared);
            }
        });

        assertThat(clients).allSatisfy(client -> assertThat(client.join()).isEmpty());
        deleter.join();
        assertConsistent();
    }

    /** All of them find the tag free when they begin. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("of several images pushed to a tag at the same time that must not move, one gets it")
    void sameTagAtOnce(boolean onceByPolicy) {
        hosted = onceByPolicy
                ? repository("docker-once", RepositoryType.HOSTED, Map.of("storage", Map.of("writePolicy", "ALLOW_ONCE")))
                : hosted.withoutReplacing();
        int clients = 8;
        for (int number = 0; number < clients; number++) {
            pushBlob("app", bytes("config " + number));
        }
        pushBlob("app", bytes("layer"));
        try (var threads = Executors.newFixedThreadPool(clients)) {
            for (int round = 0; round < 20; round++) {
                String tag = "1." + round;
                var ready = new CyclicBarrier(clients);
                List<CompletableFuture<Integer>> pushes = IntStream.range(0, clients)
                        .mapToObj(number -> CompletableFuture.supplyAsync(() -> {
                            var image = image(bytes("config " + number), bytes("layer"));
                            try {
                                ready.await();
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                            return status(pushManifest("app", tag, image));
                        }, threads))
                        .toList();

                List<Integer> statuses = pushes.stream().map(CompletableFuture::join).toList();
                assertThat(statuses).containsOnlyOnce(201).containsOnly(201, onceByPolicy ? 400 : 403);
            }
        }
        assertConsistent();
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static byte[] manifestOf(String config, String layer) {
        return json(image(bytes(config), bytes(layer)));
    }
}
