package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.CleanupPolicyJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.assets.AssetContents;
import de.bsnsoft.megarepo.repository.assets.AssetRows;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.BlobDeletions;
import de.bsnsoft.megarepo.repository.assets.StorageProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallUploadGate;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.tasks.TaskDatabase;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The cleanup against the real schema: which rows go, which blobs go, and in which order. */
@SpringBootTest(classes = TaskDatabase.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class CleanupTaskTest {

    private static final Instant LONG_AGO = Instant.now().minus(100, ChronoUnit.DAYS);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TaskDatabase.configure(registry);
    }

    @Autowired private AssetJpaRepository assets;
    @Autowired private ComponentJpaRepository components;
    @Autowired private RepositoryJpaRepository repositories;
    @Autowired private CleanupPolicyJpaRepository policies;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    private final List<String> deletedBlobs = new ArrayList<>();
    private final BlobStore blobStore = mock(BlobStore.class);
    private BlobDeletions blobDeletions;
    private AssetStore assetStore;
    private CleanupTask cleanup;
    private UUID repositoryId;

    @BeforeEach
    void setUp() {
        assets.deleteAllInBatch();
        components.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM repository_cleanup_policies");
        policies.deleteAllInBatch();
        repositories.deleteAllInBatch();
        repositoryId = repository("raw-hosted");

        var blobStoreManager = mock(BlobStoreManager.class);
        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(blobStore.delete(any())).thenAnswer(call -> deletedBlobs.add(
                call.getArgument(0, BlobRef.class).toExternalForm()));
        jdbcTemplate.update("DELETE FROM blob_deletions");
        blobDeletions = new BlobDeletions(
                jdbcTemplate, transactionManager, blobStoreManager, new StorageProperties(Duration.ZERO, false));
        assetStore = new AssetStore(
                blobStoreManager, new AssetContents(blobStoreManager), blobDeletions, new AssetRows(jdbcTemplate),
                assets, mock(FirewallUploadGate.class), mock(DownloadTracker.class), transactionManager);
        cleanup = new CleanupTask(
                new CleanupSelection(new CleanupPolicyEvaluator(), assets, components), policies, repositories,
                assetStore, new CleanupAssignments(jdbcTemplate), mock(TaskRunner.class));
    }

    /** Each page used to be found by its number, and every deletion moved unseen assets to a page already done. */
    @Test
    @DisplayName("one run finds everything there is to delete, however many pages that is")
    void nothingIsSkipped() {
        policy(Map.of("regex", "old/.*"));
        assets.saveAll(IntStream.range(0, 1750).mapToObj(i -> asset("old/%05d".formatted(i))).toList());
        assets.saveAll(IntStream.range(0, 700).mapToObj(i -> asset("new/%05d".formatted(i))).toList());

        cleanUp();

        assertThat(assets.findAll()).hasSize(700).allMatch(asset -> asset.getPath().startsWith("new/"));
        assertThat(deletedBlobs).hasSize(1750);
    }

    @Test
    @DisplayName("a blob is deleted when its row is gone for everybody, not before")
    void blobsGoAfterTheCommit() {
        policy(Map.of("regex", "old/.*"));
        assets.saveAll(IntStream.range(0, 5).mapToObj(i -> asset("old/" + i)).toList());
        var rowsAtDeletion = new ArrayList<Long>();
        doAnswer(call -> rowsAtDeletion.add(committedRowsUsing(call.getArgument(0, BlobRef.class).toExternalForm())))
                .when(blobStore).delete(any());

        cleanUp();

        assertThat(rowsAtDeletion).hasSize(5).containsOnly(0L);
    }

    @Test
    @DisplayName("if the rows cannot be deleted, their content stays")
    void failedCommitKeepsTheBlobs() {
        policy(Map.of("regex", "old/.*"));
        assets.saveAll(IntStream.range(0, 5).mapToObj(i -> asset("old/" + i)).toList());
        // Refuses at the commit, after every DELETE has succeeded.
        jdbcTemplate.execute("""
                CREATE FUNCTION refuse() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION 'commit refused'; END $$""");
        jdbcTemplate.execute("""
                CREATE CONSTRAINT TRIGGER refuse_deletion AFTER DELETE ON assets
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refuse()""");
        try {
            assertThatThrownBy(cleanup::execute).hasStackTraceContaining("commit refused");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER refuse_deletion ON assets");
            jdbcTemplate.execute("DROP FUNCTION refuse()");
        }

        blobDeletions.purge();
        assertThat(assets.count()).isEqualTo(5);
        assertThat(deletedBlobs).isEmpty();
    }

    /** Docker mounts a layer into another image by adding a row for the same blob. */
    @Test
    @DisplayName("a blob that another asset uses stays, also if that asset is in another repository")
    void sharedBlobStays() {
        policy(Map.of("regex", "old/.*"));
        var shared = assets.save(asset("old/shared"));
        var other = asset("keep/shared");
        other.setRepositoryId(repository("other"));
        other.setBlobRef(shared.getBlobRef());
        assets.save(other);

        cleanUp();

        assertThat(assets.findAll()).extracting(AssetEntity::getPath).containsExactly("keep/shared");
        assertThat(deletedBlobs).isEmpty();
    }

    @Test
    @DisplayName("a blob goes with the last of the assets that shared it")
    void sharedBlobGoesWithTheLastAsset() {
        policy(Map.of("regex", "old/.*"));
        var first = assets.save(asset("old/a"));
        var second = asset("old/b");
        second.setBlobRef(first.getBlobRef());
        assets.save(second);

        cleanUp();

        assertThat(assets.count()).isZero();
        assertThat(deletedBlobs).contains(first.getBlobRef()).containsOnly(first.getBlobRef());
    }

    @Test
    @DisplayName("an asset that is uploaded again while the cleanup runs is not deleted")
    void newUploadSurvives() {
        policy(Map.of("regex", "old/.*"));
        var first = assets.save(asset("old/1"));
        assets.save(asset("old/2"));
        var seen = assets.findById(first.getId()).orElseThrow();
        var newBlob = newBlobRef();
        jdbcTemplate.update("UPDATE assets SET blob_ref = ? WHERE id = ?", newBlob, first.getId());

        assertThat(assetStore.deleteUnchanged(List.of(seen))).isEmpty();
        seen.setBlobRef(newBlob);
        assertThat(assetStore.deleteUnchanged(List.of(seen))).hasSize(1);
    }

    @Test
    @DisplayName("assets without content are cleaned up as well")
    void assetWithoutBlob() {
        policy(Map.of("regex", "old/.*"));
        var asset = asset("old/empty");
        asset.setBlobRef(null);
        assets.save(asset);

        cleanUp();

        assertThat(assets.count()).isZero();
        assertThat(deletedBlobs).isEmpty();
    }

    @Test
    @DisplayName("the number of versions to keep holds across pages")
    void retainsVersionsAcrossPages() {
        policy(Map.of("retainNVersions", 2));
        for (int version = 1; version <= 4; version++) {
            var component = new ComponentEntity();
            component.setRepositoryId(repositoryId);
            component.setFormat("raw");
            component.setNamespace("n");
            component.setName("lib");
            component.setVersion("" + version);
            component.setCreatedAt(LONG_AGO.plus(version, ChronoUnit.DAYS));
            component.setUpdatedAt(LONG_AGO);
            var id = components.save(component).getId();
            var prefix = "v" + version + "/";
            assets.saveAll(IntStream.range(0, 300).mapToObj(i -> {
                var asset = asset(prefix + "%05d".formatted(i));
                asset.setComponentId(id);
                return asset;
            }).toList());
        }

        cleanUp();

        assertThat(assets.findAll()).hasSize(600)
                .allMatch(asset -> asset.getPath().startsWith("v3/") || asset.getPath().startsWith("v4/"));
    }

    @Test
    @DisplayName("an interrupted cleanup stops")
    void stopsWhenInterrupted() {
        policy(Map.of("regex", "old/.*"));
        assets.save(asset("old/1"));

        Thread.currentThread().interrupt();

        assertThatThrownBy(cleanup::execute).isInstanceOf(CancellationException.class);
        assertThat(Thread.interrupted()).isFalse();
        assertThat(assets.count()).isEqualTo(1);
    }

    /** The cleanup, and what the task "Compact blob store" does when the grace period is over. */
    private void cleanUp() {
        cleanup.execute();
        blobDeletions.purge();
    }

    private static long committedRowsUsing(String blobRef) throws SQLException {
        try (var connection = TaskDatabase.connect();
                var statement = connection.prepareStatement("SELECT count(*) FROM assets WHERE blob_ref = ?")) {
            statement.setString(1, blobRef);
            var result = statement.executeQuery();
            result.next();
            return result.getLong(1);
        }
    }

    private void policy(Map<String, Object> criteria) {
        var policy = new CleanupPolicyEntity();
        policy.setName("policy");
        policy.setFormat("raw");
        policy.setCriteria(criteria);
        policy.setCreatedAt(Instant.now());
        policies.save(policy);
        jdbcTemplate.update(
                "INSERT INTO repository_cleanup_policies (repository_id, policy_name) VALUES (?, 'policy')",
                repositoryId);
    }

    private UUID repository(String name) {
        var repository = new RepositoryEntity();
        repository.setName(name);
        repository.setFormat("raw");
        repository.setType("HOSTED");
        repository.setBlobStoreName("default");
        repository.setCreatedAt(Instant.now());
        repository.setUpdatedAt(Instant.now());
        return repositories.save(repository).getId();
    }

    private AssetEntity asset(String path) {
        var asset = new AssetEntity();
        asset.setRepositoryId(repositoryId);
        asset.setFormat("raw");
        asset.setPath(path);
        asset.setBlobRef(newBlobRef());
        asset.setLastModified(LONG_AGO);
        asset.setCreatedAt(LONG_AGO);
        asset.setUpdatedAt(LONG_AGO);
        return asset;
    }

    private static String newBlobRef() {
        return new BlobRef("default", UUID.randomUUID().toString()).toExternalForm();
    }
}
