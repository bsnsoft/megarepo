package de.bsnsoft.megarepo.database.migration;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/** V27 on an installation that has artifacts: every way a blob can lose its asset is noted. */
class BlobDeletionMigrationTest {

    private Connection connection;

    @BeforeEach
    void upgrade() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("blob_deletions");
        flyway(jdbcUrl, "24").migrate();
        connection = PostgresTestSupport.connect(jdbcUrl);
        execute("INSERT INTO repositories (name, format, type, blob_store_name) "
                + "VALUES ('kept', 'raw', 'HOSTED', 'default'), ('deleted', 'raw', 'HOSTED', 'default')");
        execute("INSERT INTO assets (repository_id, format, path, blob_ref, size) "
                + "SELECT id, 'raw', path, 'default@' || name || '-' || path, 7 "
                + "FROM repositories, (VALUES ('a'), ('b'), ('c')) AS files (path)");
        flyway(jdbcUrl, "latest").migrate();
    }

    @AfterEach
    void close() throws SQLException {
        connection.close();
    }

    @Test
    @DisplayName("the upgrade itself notes nothing, and schedules the first check soon")
    void upgradeDeletesNothing() throws SQLException {
        assertThat(marked()).isEmpty();
        assertThat(query("SELECT type, next_run BETWEEN now() AND now() + INTERVAL '1 hour' FROM scheduled_tasks "
                + "WHERE type LIKE 'blobstore.%' ORDER BY type")).containsEntry("blobstore.check", "t");
    }

    @Test
    @DisplayName("replacing the content of an asset notes the old blob, any other change nothing")
    void replacedContent() throws SQLException {
        execute("UPDATE assets SET last_downloaded = now(), updated_at = now(), blob_ref = blob_ref");
        assertThat(marked()).isEmpty();

        execute("UPDATE assets SET blob_ref = 'default@new', size = 9 WHERE blob_ref = 'default@kept-a'");
        assertThat(marked()).isEqualTo(Map.of("default@kept-a", "7"));
    }

    @Test
    @DisplayName("deleting assets notes their blobs, once each and in the same transaction")
    void deletedAssets() throws SQLException {
        execute("UPDATE assets SET blob_ref = 'default@shared' WHERE path IN ('a', 'b')");
        execute("DELETE FROM blob_deletions");

        connection.setAutoCommit(false);
        execute("DELETE FROM assets");
        assertThat(marked()).containsOnlyKeys("default@shared", "default@kept-c", "default@deleted-c");
        connection.rollback();
        connection.setAutoCommit(true);

        assertThat(marked()).isEmpty();
    }

    @Test
    @DisplayName("deleting a repository notes the blobs of all its assets")
    void deletedRepository() throws SQLException {
        execute("DELETE FROM repositories WHERE name = 'deleted'");

        assertThat(marked()).containsOnlyKeys("default@deleted-a", "default@deleted-b", "default@deleted-c");
    }

    private Map<String, String> marked() throws SQLException {
        return query("SELECT blob_ref, size FROM blob_deletions");
    }

    private Map<String, String> query(String sql) throws SQLException {
        Map<String, String> result = new TreeMap<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                result.put(rows.getString(1), rows.getString(2));
            }
        }
        return result;
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static Flyway flyway(String jdbcUrl, String target) {
        return Flyway.configure()
                .dataSource(jdbcUrl, PostgresTestSupport.USERNAME, PostgresTestSupport.PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false)
                .target(MigrationVersion.fromVersion(target))
                .load();
    }
}
