package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.CleanupPolicyJpaRepository;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupAssignments;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupPolicyEvaluator;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupSelection;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupTask;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

/** Cleanup policies decide about tags and manifests; layers go with the garbage collection. */
class DockerCleanupTest extends DockerRegistryTest {

    private static final Map<String, Object> NOT_DOWNLOADED_FOR_30_DAYS = Map.of("lastDownloaded", 30);

    @Autowired private CleanupPolicyJpaRepository policies;

    @Test
    @DisplayName("an image in use keeps layers nobody has downloaded for a long time")
    void layersOfAnImageInUse() {
        pushImage("app", "1.0", "config", "layer");
        age(Duration.ofDays(100));
        // The client has the layers already and only asks what the tag points to.
        request("HEAD", "v2/app/manifests/1.0");
        awaitDownloadNoted("v2/app/manifests/1.0");

        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);
        garbageCollector.execute();

        assertThat(pull("app", "1.0")).isEmpty();
        assertThat(paths()).hasSize(4);
    }

    /** Docker 29 and containerd: HEAD for the tag, then everything by digest. The tag itself is never downloaded. */
    @Test
    @DisplayName("a pull by digest counts for the tags that point to it")
    void pullByDigest() {
        String digest = digest(json(pushImage("app", "1.0", "config", "layer")));
        age(Duration.ofDays(100));
        request("GET", "v2/app/manifests/" + digest);
        awaitDownloadNoted("v2/app/manifests/1.0");

        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);

        assertThat(pull("app", "1.0")).isEmpty();
    }

    @Test
    @DisplayName("an unused image goes: tag and manifest with the policy, layers with the garbage collection")
    void unusedImage() {
        pushImage("app", "1.0", "config", "layer");
        pushImage("other", "1.0", "other config", "layer");
        age(Duration.ofDays(100));
        request("HEAD", "v2/other/manifests/1.0");
        awaitDownloadNoted("v2/other/manifests/1.0");

        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);
        assertThat(paths()).noneMatch(path -> path.startsWith("v2/app/manifests/"));
        assertThat(paths()).filteredOn(path -> path.startsWith("v2/app/blobs/")).hasSize(2);
        assertThat(componentRepository.findAll()).as("the component list")
                .extracting(ComponentEntity::getName).contains("other").doesNotContain("app");

        garbageCollector.execute();
        assertThat(paths()).doesNotContain("v2/app/blobs/" + digest(bytes("config")));
        assertThat(pull("other", "1.0")).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("platforms nobody pulls stay as long as their index does, and go with it")
    void platformsOfAnIndex() {
        byte[] amd64 = json(pushImage("app", null, "amd64", "layer amd64"));
        byte[] arm64 = json(pushImage("app", null, "arm64", "layer arm64"));
        pushManifest("app", "1.0", index(amd64, arm64));
        age(Duration.ofDays(100));
        request("GET", "v2/app/manifests/1.0");
        request("GET", "v2/app/manifests/" + digest(amd64));
        awaitDownloadNoted("v2/app/manifests/1.0");

        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);
        assertThat(pull("app", "1.0")).isEmpty();

        jdbc.update("UPDATE assets SET last_downloaded = now() - INTERVAL '100 days'");
        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);
        garbageCollector.execute();
        assertThat(paths()).isEmpty();
        assertConsistent();
    }

    @Test
    @DisplayName("a manifest stays while a tag points to it, whatever the policy says about its path")
    void manifestOfATagThatStays() {
        pushImage("app", "1.0-SNAPSHOT", "config", "layer");
        pushImage("app", "1.0", "config 2", "layer");
        age(Duration.ofDays(100));

        // Paths with a digest look like releases, too.
        cleanUp(Map.of("releaseType", "RELEASES", "lastBlobUpdated", 30));

        assertThat(paths()).doesNotContain("v2/app/manifests/1.0");
        assertThat(pull("app", "1.0-SNAPSHOT")).isEmpty();
        assertThat(paths()).filteredOn(path -> path.contains("/manifests/sha256:")).hasSize(1);
    }

    @Test
    @DisplayName("a signature stays with its image and goes with it")
    void signature() {
        byte[] image = json(pushImage("app", "1.0", "config", "layer"));
        pushBlob("app", bytes("{}"));
        pushBlob("app", bytes("signature"));
        Map<String, Object> attached = image(bytes("{}"), bytes("signature"));
        attached.put("subject", descriptor(MANIFEST, image));
        pushManifest("app", digest(json(attached)), attached);
        String fallbackTag = digest(image).replace(':', '-');
        pushManifest("app", fallbackTag, index(json(attached)));
        pushImage("app", fallbackTag + ".sig", "cosign", "cosign layer");
        age(Duration.ofDays(100));
        request("GET", "v2/app/manifests/1.0");
        awaitDownloadNoted("v2/app/manifests/1.0");

        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);
        assertThat(pull("app", digest(json(attached)))).isEmpty();
        assertThat(pull("app", fallbackTag)).isEmpty();
        assertThat(pull("app", fallbackTag + ".sig")).isEmpty();

        // The pulls above are noted in the background. The last one must not arrive after the update.
        awaitDownloadNoted("v2/app/manifests/" + fallbackTag + ".sig");
        jdbc.update("UPDATE assets SET last_downloaded = now() - INTERVAL '100 days'");
        cleanUp(NOT_DOWNLOADED_FOR_30_DAYS);
        assertThat(paths()).noneMatch(path -> path.contains("/manifests/"));
    }

    @Test
    @DisplayName("if an index cannot be read, only tags are deleted")
    void unreadableIndex() {
        byte[] amd64 = json(pushImage("app", null, "amd64", "layer amd64"));
        pushManifest("app", "1.0", index(amd64));
        pushImage("app", "old", "config", "layer");
        age(Duration.ofDays(100));
        removeContent("v2/app/manifests/1.0");

        cleanUp(Map.of("regex", ".*(old|sha256:.*)"));

        assertThat(paths()).doesNotContain("v2/app/manifests/old").contains("v2/app/manifests/" + digest(amd64));
    }

    @Test
    @DisplayName("a manifest that is pushed again while the cleanup runs stays")
    void pushedWhileCleaning() {
        String digest = digest(json(pushImage("app", null, "config", "layer")));
        age(Duration.ofDays(100));
        var seen = asset("v2/app/manifests/" + digest);

        pushImage("app", "1.0", "config", "layer");

        assertThat(assetStore.deleteUnchanged(List.of(seen))).isEmpty();
    }

    private void cleanUp(Map<String, Object> criteria) {
        var policy = new CleanupPolicyEntity();
        policy.setName("policy");
        policy.setFormat("docker");
        policy.setCriteria(criteria);
        policy.setCreatedAt(Instant.now());
        policies.save(policy);
        jdbc.update("INSERT INTO repository_cleanup_policies (repository_id, policy_name) VALUES (?, 'policy') "
                + "ON CONFLICT DO NOTHING", hosted.id());
        new CleanupTask(
                        new CleanupSelection(
                                new CleanupPolicyEvaluator(List.of(new DockerCleanupGuard(assets))),
                                assetRepository, componentRepository),
                        policies, repositoryRepository, assetStore, new CleanupAssignments(jdbc),
                        mock(TaskRunner.class))
                .execute();
    }

    /** Downloads are noted in the background. */
    private void awaitDownloadNoted(String path) {
        await().atMost(Duration.ofSeconds(10)).until(() -> asset(path).getLastDownloaded() != null);
    }
}
