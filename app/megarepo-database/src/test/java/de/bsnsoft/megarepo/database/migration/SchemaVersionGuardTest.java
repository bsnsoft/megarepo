package de.bsnsoft.megarepo.database.migration;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import de.bsnsoft.megarepo.database.config.SchemaNewerThanApplicationException;
import de.bsnsoft.megarepo.database.config.SchemaVersionGuard;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** An old version must not run on a database that a newer one has migrated. */
class SchemaVersionGuardTest {

    private final SchemaVersionGuard guard = new SchemaVersionGuard("0.11.0");

    @Test
    @DisplayName("a database migrated by a newer version is refused and left alone")
    void newerDatabase() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("guard_newer");
        Flyway flyway = flyway(jdbcUrl, "19");
        flyway.migrate();
        pretendMigration(jdbcUrl, "998", "something newer");
        pretendMigration(jdbcUrl, "999", "more of it");

        // V20 and later are pending: they must not be applied on top either.
        assertThatThrownBy(() -> guard.migrate(flyway(jdbcUrl, null)))
                .isInstanceOf(SchemaNewerThanApplicationException.class)
                .hasMessageContaining("version 999 (more of it)")
                .hasMessageContaining("MegaRepo 0.11.0 knows only up to version " + newestVersion())
                .hasMessageContaining("Nothing has been changed");
        assertThat(count(jdbcUrl, "version IN ('20', '21')")).isZero();
    }

    @Test
    @DisplayName("who allows it explicitly gets the old behavior")
    void allowedExplicitly() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("guard_allowed");
        flyway(jdbcUrl, null).migrate();
        pretendMigration(jdbcUrl, "999", "something newer");

        guard.migrate(Flyway.configure()
                .configuration(flyway(jdbcUrl, null).getConfiguration())
                .ignoreMigrationPatterns("*:future")
                .load());

        assertThat(count(jdbcUrl, "NOT success")).isZero();
    }

    @Test
    @DisplayName("an empty and an older database are migrated")
    void olderDatabase() throws SQLException {
        String empty = PostgresTestSupport.freshDatabase("guard_empty");
        guard.migrate(flyway(empty, null));
        assertThat(count(empty, "version = '" + newestVersion() + "' AND success")).isEqualTo(1);

        String older = PostgresTestSupport.freshDatabase("guard_older");
        flyway(older, "19").migrate();
        guard.migrate(flyway(older, null));
        assertThat(count(older, "version = '" + newestVersion() + "' AND success")).isEqualTo(1);
    }

    /** As the application configures it, optionally as a version that ends earlier. */
    private static Flyway flyway(String jdbcUrl, String target) {
        var configuration = Flyway.configure()
                .dataSource(jdbcUrl, PostgresTestSupport.USERNAME, PostgresTestSupport.PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false)
                .ignoreMigrationPatterns(new String[0]);
        return (target == null ? configuration : configuration.target(MigrationVersion.fromVersion(target))).load();
    }

    private static String newestVersion() {
        var all = Flyway.configure()
                .dataSource(PostgresTestSupport.defaultJdbcUrl(), PostgresTestSupport.USERNAME, PostgresTestSupport.PASSWORD)
                .locations("classpath:db/migration").load().info().all();
        return all[all.length - 1].getVersion().getVersion();
    }

    private static void pretendMigration(String jdbcUrl, String version, String description) throws SQLException {
        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO flyway_schema_history (installed_rank, version, description, type, script, "
                    + "checksum, installed_by, execution_time, success) SELECT max(installed_rank) + 1, '" + version
                    + "', '" + description + "', 'SQL', 'V" + version + ".sql', 1, 'megarepo', 1, true "
                    + "FROM flyway_schema_history");
        }
    }

    private static int count(String jdbcUrl, String condition) throws SQLException {
        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement();
             ResultSet result =
                     statement.executeQuery("SELECT count(*) FROM flyway_schema_history WHERE " + condition)) {
            result.next();
            return result.getInt(1);
        }
    }
}
