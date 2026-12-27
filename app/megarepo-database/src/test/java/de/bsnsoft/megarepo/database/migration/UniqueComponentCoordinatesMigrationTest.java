package de.bsnsoft.megarepo.database.migration;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V22 on a database that already contains what V1's constraint let through:
 * several component rows for one coordinate without a namespace.
 */
class UniqueComponentCoordinatesMigrationTest {

    private static final String REPO_A = "00000000-0000-0000-0000-00000000000a";
    private static final String REPO_B = "00000000-0000-0000-0000-00000000000b";

    /** The row that has to survive: the oldest of its coordinate. */
    private static final String OLDEST = "10000000-0000-0000-0000-000000000009";
    private static final String NEWER = "10000000-0000-0000-0000-000000000001";
    private static final String NEWEST = "10000000-0000-0000-0000-000000000002";

    @Test
    @DisplayName("merges duplicate components, keeps every asset, and closes the gap")
    void mergesDuplicatesWithoutLosingAssets() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("component_duplicates");
        flyway(jdbcUrl).target("19").load().migrate();

        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement()) {
            for (String repo : List.of(REPO_A, REPO_B)) {
                statement.executeUpdate("""
                        INSERT INTO repositories (id, name, format, type, blob_store_name)
                        VALUES ('%s', 'repo-%s', 'pypi', 'PROXY', 'default')
                        """.formatted(repo, repo.substring(repo.length() - 1)));
            }
            component(statement, OLDEST, REPO_A, null, "numpy", "2.0.0", "2026-01-01", "{\"license\": \"BSD\"}");
            component(statement, NEWER, REPO_A, null, "numpy", "2.0.0", "2026-01-02",
                    "{\"license\": \"other\", \"description\": \"arrays\"}");
            component(statement, NEWEST, REPO_A, null, "numpy", "2.0.0", "2026-01-03", "{}");
            // None of these is a duplicate: another version, another repository, a namespace.
            component(statement, "10000000-0000-0000-0000-000000000003", REPO_A, null, "numpy", "2.0.1",
                    "2026-01-03", "{}");
            component(statement, "10000000-0000-0000-0000-000000000004", REPO_B, null, "numpy", "2.0.0",
                    "2026-01-03", "{}");
            component(statement, "10000000-0000-0000-0000-000000000005", REPO_A, "scope", "numpy", "2.0.0",
                    "2026-01-03", "{}");

            asset(statement, OLDEST, "packages/numpy-linux.whl");
            asset(statement, NEWER, "packages/numpy-macos.whl");
            asset(statement, NEWER, "packages/numpy.tar.gz");
            asset(statement, NEWEST, "packages/numpy-windows.whl");
            statement.executeUpdate("""
                    INSERT INTO firewall_quarantine
                        (repository_id, repository_name, component_key, component_id, reason_code)
                    VALUES ('%s', 'repo-a', 'pkg:pypi/numpy@2.0.0', '%s', 'MIN_AGE')
                    """.formatted(REPO_A, NEWEST));
        }

        Flyway latest = flyway(jdbcUrl).load();
        assertThat(latest.migrate().success).isTrue();
        latest.validate();

        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement()) {
            assertThat(strings(statement, """
                    SELECT id FROM components
                    WHERE repository_id = '%s' AND namespace IS NULL AND name = 'numpy' AND version = '2.0.0'
                    """.formatted(REPO_A))).containsExactly(OLDEST);
            assertThat(strings(statement, "SELECT count(*) FROM components")).containsExactly("4");

            assertThat(strings(statement, "SELECT path FROM assets WHERE component_id = '%s' ORDER BY path"
                    .formatted(OLDEST)))
                    .as("every file of the version now hangs off the row that stayed")
                    .containsExactly(
                            "packages/numpy-linux.whl",
                            "packages/numpy-macos.whl",
                            "packages/numpy-windows.whl",
                            "packages/numpy.tar.gz");
            assertThat(strings(statement, "SELECT count(*) FROM assets WHERE blob_ref IS NOT NULL"))
                    .containsExactly("4");
            assertThat(strings(statement, "SELECT component_id FROM firewall_quarantine"))
                    .as("a held component stays linked instead of losing its reference")
                    .containsExactly(OLDEST);
            assertThat(strings(statement,
                    "SELECT attributes->>'license' || '/' || (attributes->>'description') FROM components WHERE id = '%s'"
                            .formatted(OLDEST)))
                    .as("attributes are combined; the surviving row wins where both have a value")
                    .containsExactly("BSD/arrays");

            assertThatThrownBy(() -> component(statement, "10000000-0000-0000-0000-000000000006", REPO_A, null,
                    "numpy", "2.0.0", "2026-01-04", "{}"))
                    .as("the schema itself refuses a second row now")
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("components_coordinates_key");
        }
    }

    private static FluentConfiguration flyway(String jdbcUrl) {
        return Flyway.configure()
                .dataSource(jdbcUrl, PostgresTestSupport.USERNAME, PostgresTestSupport.PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false);
    }

    private static void component(
            Statement statement, String id, String repo, String namespace, String name, String version,
            String createdAt, String attributes) throws SQLException {
        statement.executeUpdate("""
                INSERT INTO components (id, repository_id, format, namespace, name, version, created_at, attributes)
                VALUES ('%s', '%s', 'pypi', %s, '%s', '%s', '%s', '%s')
                """.formatted(id, repo, namespace == null ? "NULL" : "'" + namespace + "'",
                name, version, createdAt, attributes));
    }

    private static void asset(Statement statement, String componentId, String path) throws SQLException {
        statement.executeUpdate("""
                INSERT INTO assets (repository_id, component_id, format, path, blob_ref)
                VALUES ('%s', '%s', 'pypi', '%s', 'default@vol-00/chap-00/%s')
                """.formatted(REPO_A, componentId, path, path.hashCode()));
    }

    private static List<String> strings(Statement statement, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }
}
