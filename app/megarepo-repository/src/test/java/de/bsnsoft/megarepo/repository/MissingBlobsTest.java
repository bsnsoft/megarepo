package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.repository.MissingBlobs.MissingBlob;
import de.bsnsoft.megarepo.repository.advisory.AdvisoryDatabaseTest;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Which assets have lost their content, asked of the real schema. */
class MissingBlobsTest extends AdvisoryDatabaseTest {

    @Autowired private DataSource dataSource;

    private final BlobStore blobStore = mock(BlobStore.class);
    private JdbcTemplate jdbc;
    private MissingBlobs missingBlobs;
    private UUID repositoryId;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        repositoryId = repository();
        // Blobs with "gone" in their name are gone.
        when(blobStore.exists(any())).thenAnswer(call ->
                !call.getArgument(0, BlobRef.class).blobId().contains("gone"));
        var stores = mock(BlobStoreManager.class);
        when(stores.get("default")).thenReturn(blobStore);
        when(stores.get("removed")).thenThrow(new IllegalArgumentException("Blob store not found: removed"));
        missingBlobs = new MissingBlobs(jdbc, stores, List.of());
    }

    @Test
    @DisplayName("lists what is missing and changes nothing")
    void listsMissing() {
        asset("fine", "default@fine");
        asset("without content", null);
        asset("lost", "default@gone");
        asset("store removed", "removed@x");

        var result = missingBlobs.find(repositoryId, null);

        assertThat(result.missing()).extracting(MissingBlob::path).containsExactlyInAnyOrder("lost", "store removed");
        assertThat(result.missing()).allSatisfy(asset -> assertThat(asset.format()).isEqualTo("docker"));
        assertThat(result.checked()).isEqualTo(3);
        assertThat(result.next()).isNull();
        assertThat(count()).isEqualTo(4);
        verify(blobStore, never()).delete(any());
    }

    @Test
    @DisplayName("only the repository asked for, or all of them")
    void byRepository() {
        asset("lost", "default@gone-1");
        UUID first = repositoryId;
        repositoryId = repository();
        asset("lost elsewhere", "default@gone-2");

        assertThat(missingBlobs.find(first, null).missing()).extracting(MissingBlob::path).containsExactly("lost");
        assertThat(allMissing(null, Duration.ofMinutes(1))).contains("lost", "lost elsewhere");
    }

    @Test
    @DisplayName("a check that takes too long for one request goes on in the next, without gaps or repetitions")
    void continues() {
        jdbc.update("""
                INSERT INTO assets (repository_id, format, path, blob_ref)
                SELECT ?, 'docker', 'p' || n, 'default@' || CASE WHEN n % 100 = 0 THEN 'gone' ELSE 'fine' END || n
                FROM generate_series(1, 1700) n
                """, repositoryId);

        assertThat(missingBlobs.find(repositoryId, null, Duration.ZERO).next()).isNotNull();
        assertThat(allMissing(repositoryId, Duration.ZERO)).hasSize(17).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("a store that does not answer is an error, not a list of everything")
    void storeDown() {
        asset("fine", "default@fine");
        doThrow(new IllegalStateException("S3 is down")).when(blobStore).exists(any());

        assertThatThrownBy(() -> missingBlobs.find(repositoryId, null)).hasMessage("S3 is down");
    }

    private List<String> allMissing(UUID repository, Duration timeLimit) {
        var paths = new ArrayList<String>();
        UUID position = null;
        do {
            var result = missingBlobs.find(repository, position, timeLimit);
            result.missing().forEach(asset -> paths.add(asset.path()));
            position = result.next();
        } while (position != null);
        return paths;
    }

    private UUID repository() {
        return jdbc.queryForObject(
                "INSERT INTO repositories (name, format, type, blob_store_name) VALUES (?, 'docker', 'HOSTED', 'default') RETURNING id",
                UUID.class, "missing-" + UUID.randomUUID());
    }

    private void asset(String path, String blobRef) {
        jdbc.update("INSERT INTO assets (repository_id, format, path, blob_ref) VALUES (?, 'docker', ?, ?)",
                repositoryId, path, blobRef);
    }

    private long count() {
        return jdbc.queryForObject("SELECT count(*) FROM assets WHERE repository_id = ?", Long.class, repositoryId);
    }
}
