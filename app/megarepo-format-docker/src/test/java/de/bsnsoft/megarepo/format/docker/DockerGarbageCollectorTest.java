package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerGarbageCollectorTest extends DockerRegistryTest {

    private static final Duration LONG_AGO = Duration.ofDays(30);

    @Test
    @DisplayName("layers no manifest refers to are deleted, those of an image are not")
    void deletesOrphans() {
        pushImage("app", "1.0", "config", "layer");
        pushBlob("app", bytes("orphan"));
        age(LONG_AGO);

        garbageCollector.execute();

        assertThat(status(request("GET", "v2/app/blobs/" + digest(bytes("orphan"))))).isEqualTo(404);
        assertThat(pull("app", "1.0")).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("a push that is not finished keeps its layers")
    void runningPush() {
        pushBlob("app", bytes("config"));
        pushBlob("app", bytes("layer"));

        garbageCollector.execute();

        assertThat(status(pushManifest("app", "1.0", image(bytes("config"), bytes("layer"))))).isEqualTo(201);
        assertThat(pull("app", "1.0")).isEmpty();
    }

    /** The client asks for the layer, gets a yes and does not upload it. Its age has no meaning from then on. */
    @Test
    @DisplayName("an old, unused layer is safe once a push has found it")
    void pushFindsAnOldLayer() {
        pushBlob("app", bytes("config"));
        pushBlob("app", bytes("layer"));
        age(LONG_AGO);

        assertThat(pushBlob("app", bytes("config"))).as("uploaded").isFalse();
        assertThat(pushBlob("app", bytes("layer"))).as("uploaded").isFalse();
        garbageCollector.execute();

        assertThat(status(pushManifest("app", "1.0", image(bytes("config"), bytes("layer"))))).isEqualTo(201);
        assertThat(pull("app", "1.0")).isEmpty();
    }

    @Test
    @DisplayName("a manifest that arrives after the layers were found unused saves them")
    void manifestArrivesDuringTheRun() {
        pushBlob("app", bytes("config"));
        pushBlob("app", bytes("layer"));
        age(LONG_AGO);
        Instant cutoff = Instant.now().minus(GRACE_PERIOD);
        var candidates = assets.blobsUntouchedSince(hosted.id(), cutoff);
        assertThat(candidates).hasSize(2);

        pushManifest("app", "1.0", image(bytes("config"), bytes("layer")));

        assertThat(candidates).noneMatch(row -> assets.deleteIfUntouchedSince(row, cutoff));
        assertThat(pull("app", "1.0")).isEmpty();
    }

    @Test
    @DisplayName("nested indexes, attached manifests and images without a tag count as in use")
    void everyKindOfManifest() {
        byte[] amd64 = json(pushImage("app", null, "amd64", "layer amd64"));
        byte[] arm64 = json(pushImage("app", null, "arm64", "layer arm64"));
        Map<String, Object> index = index(amd64, arm64);
        pushManifest("app", digest(json(index)), index);
        Map<String, Object> outer = index(json(index));
        outer.put("mediaType", "application/vnd.docker.distribution.manifest.list.v2+json");
        assertThat(status(pushManifest("app", "nested", outer))).isEqualTo(201);

        pushBlob("app", bytes("{}"));
        pushBlob("app", bytes("signature"));
        Map<String, Object> signature = image(bytes("{}"), bytes("signature"));
        signature.put("subject", descriptor(MANIFEST, amd64));
        pushManifest("app", digest(json(signature)), signature);

        pushImage("app", "moving", "old", "old layer");
        pushImage("app", "moving", "new", "new layer");
        age(LONG_AGO);

        garbageCollector.execute();

        assertThat(pull("app", "nested")).isEmpty();
        assertThat(pull("app", digest(json(signature)))).isEmpty();
        assertThat(pull("app", digest(json(image(bytes("old"), bytes("old layer")))))).isEmpty();
        assertThat(pull("app", "moving")).isEmpty();
    }

    @Test
    @DisplayName("manifest types with other fields keep their blobs as well")
    void otherManifestTypes() {
        // BuildKit lists the layers of its cache in an index; Docker's schema 1 calls them blobSum.
        for (String blob : List.of("cache", "schema1", "unknown", "layer in another image")) {
            pushBlob("app", bytes(blob));
        }
        pushManifest("app", "buildcache", index(bytes("cache")));
        storeAsIs("app", "schema1", "{\"schemaVersion\":1,\"fsLayers\":[{\"blobSum\":\"%s\"}]}", "schema1");
        storeAsIs("app", "future", "{\"mediaType\":\"x\",\"parts\":{\"a\":[{\"ref\":\"%s\"}]}}", "unknown");
        storeAsIs("legacy", "1", "{\"schemaVersion\":2,\"layers\":[{\"digest\":\"%s\"}]}", "layer in another image");
        age(LONG_AGO);

        garbageCollector.execute();

        assertThat(paths()).filteredOn(path -> path.contains("/blobs/")).hasSize(4);
    }

    @Test
    @DisplayName("if a manifest cannot be read, the repository is left alone, and the others are not")
    void unreadableManifest() {
        pushImage("app", "1.0", "config", "layer");
        pushBlob("app", bytes("orphan"));
        String digest = digest(json(image(bytes("config"), bytes("layer"))));
        removeContent("v2/app/manifests/1.0");
        var second = repository("docker-second", RepositoryType.HOSTED, Map.of());
        jdbc.update("INSERT INTO assets (repository_id, format, path, checksum_sha256) VALUES (?, 'docker', ?, 'x')",
                second.id(), "v2/app/blobs/sha256:x");
        age(LONG_AGO);

        assertThatThrownBy(garbageCollector::execute)
                .hasMessageContaining("docker-hosted")
                .hasMessageContaining("v2/app/manifests/1.0")
                .hasMessageContaining("v2/app/manifests/" + digest);

        assertThat(paths()).filteredOn(path -> path.contains("/blobs/"))
                .hasSize(3)
                .doesNotContain("v2/app/blobs/sha256:x");
    }

    @Test
    @DisplayName("an empty or cut-off manifest is unreadable, not a manifest without layers")
    void truncatedManifest() {
        for (String content : List.of("", "{\"schemaVersion\":2,\"layers\":[{\"dig")) {
            jdbc.update("DELETE FROM assets");
            pushBlob("app", bytes("layer"));
            storeAsIs("app", "1.0", content, "layer");
            age(LONG_AGO);

            assertThatThrownBy(garbageCollector::execute).hasMessageContaining("cannot be read");
            assertThat(paths()).contains("v2/app/blobs/" + digest(bytes("layer")));
        }
    }

    @Test
    @DisplayName("one readable copy of a manifest is enough")
    void damagedCopy() {
        pushImage("app", "1.0", "config", "layer");
        pushBlob("app", bytes("orphan"));
        jdbc.update("UPDATE assets SET blob_ref = 'default@vol-00/chap-000/gone' WHERE path = 'v2/app/manifests/1.0'");
        age(LONG_AGO);

        garbageCollector.execute();

        assertThat(paths()).doesNotContain("v2/app/blobs/" + digest(bytes("orphan")));
        assertThat(pull("app", "1.0")).isEmpty();
    }

    @Test
    @DisplayName("an upload is given up when nothing arrives any more, not when it takes long")
    void idleUploads() throws IOException {
        var impatient = new DockerUploads(
                new DockerProperties(new DockerProperties.Gc(Duration.ofMillis(300)), new DockerProperties.Proxy(List.of())),
                new TemporaryFiles(temporaryDirectory));
        var slow = impatient.start(hosted.id(), "app");
        var abandoned = impatient.start(hosted.id(), "app");

        for (int chunk = 0; chunk < 5; chunk++) {
            sleep(100);
            slow.append(new ByteArrayInputStream(bytes("chunk")), Optional.empty());
            impatient.discardIdle();
        }

        assertThat(impatient.find(slow.id(), hosted.id(), "app")).isPresent();
        assertThat(impatient.find(abandoned.id(), hosted.id(), "app")).isEmpty();
        assertThat(abandoned.file()).doesNotExist();
        impatient.discard(slow);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** As an earlier version could have stored it, without any check. */
    private void storeAsIs(String image, String tag, String manifest, String blob) {
        byte[] content = bytes(manifest.formatted(digest(bytes(blob))));
        var stored = blobStores.get("default").store(new ByteArrayInputStream(content), Map.of());
        jdbc.update(
                "INSERT INTO assets (repository_id, format, path, blob_ref, checksum_sha256, size) VALUES (?, 'docker', ?, ?, ?, ?)",
                hosted.id(), "v2/" + image + "/manifests/" + tag, stored.toExternalForm(),
                digest(content).substring(7), content.length);
    }
}
