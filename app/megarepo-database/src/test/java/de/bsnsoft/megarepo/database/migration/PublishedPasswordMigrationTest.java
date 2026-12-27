package de.bsnsoft.megarepo.database.migration;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V21 has to tell a new installation from an existing one, and the two mistakes it
 * could make are not equal: taking a new one for existing leaves a public password in
 * place, taking an existing one for new locks the administrator out.
 */
class PublishedPasswordMigrationTest {

    private static final String SHIPPED_BY_V2 = "$2a$10$kP5UMwSLkIITjQpBVfVJ4OLbszEagEoO5k1gIpmB7Ox2VmSTSEG3C";
    private static final String SHIPPED_BY_V3 = "$2a$10$PA.MVRspi1fFbheoNZtGOOTeOY9Q2LiaHZKbkWRORPF5wvvpKHhQS";
    private static final String PENDING = "!initial-password-pending";
    private static final String CHOSEN = "$2a$10$abcdefghijklmnopqrstuuJ5yQeKq0sXw1vYb7c3Z8nR2mT4pL6aC";

    @Test
    @DisplayName("new installation: no account is left with a published password")
    void newInstallation() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("pw_new");

        migrate(jdbcUrl, null);

        assertThat(hash(jdbcUrl, "admin")).isEqualTo(PENDING);
        assertThat(query(jdbcUrl, "SELECT status FROM users WHERE user_id = 'admin'")).isEqualTo("CHANGE_PASSWORD");
        assertThat(hash(jdbcUrl, "anonymous")).startsWith("!");
        // The guest account itself, which anonymous access borrows, is unchanged.
        assertThat(query(jdbcUrl, "SELECT status FROM users WHERE user_id = 'anonymous'")).isEqualTo("ACTIVE");
        assertThat(query(jdbcUrl, "SELECT role_id FROM user_roles WHERE user_id = 'anonymous'"))
                .isEqualTo("nx-anonymous");
        // A migration that wrote a secret would publish it.
        assertThat(query(jdbcUrl, "SELECT count(*) FROM instance_secrets")).isEqualTo("0");
    }

    @Test
    @DisplayName("a first start of the old version that died after its migrations still counts as new")
    void interruptedFirstStart() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("pw_interrupted");
        migrate(jdbcUrl, "19");

        migrate(jdbcUrl, null);

        assertThat(hash(jdbcUrl, "admin")).isEqualTo(PENDING);
    }

    /** Each of these alone is proof that somebody has run, and possibly secured, this installation. */
    @ParameterizedTest
    @ValueSource(strings = {
        "INSERT INTO repositories (name, format, type, blob_store_name) VALUES ('r', 'raw', 'HOSTED', 'default')",
        "INSERT INTO blob_stores (name, type) VALUES ('raw-hosted', 'File')",
        "INSERT INTO users (user_id, first_name, last_name, email, password_hash) VALUES ('u', 'U', 'U', 'u@x', 'h')",
        "INSERT INTO audit_log (action, repository) VALUES ('DOWNLOAD', 'r')",
        "UPDATE users SET email = 'ops@example.com', updated_at = NOW() + INTERVAL '1 second' WHERE user_id = 'admin'"
    })
    @DisplayName("existing installation: the admin login is not touched")
    void existingInstallation(String evidence) throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("pw_existing");
        migrate(jdbcUrl, "19");
        execute(jdbcUrl, evidence);

        migrate(jdbcUrl, null);

        assertThat(hash(jdbcUrl, "admin")).isEqualTo(SHIPPED_BY_V3);
        assertThat(hash(jdbcUrl, "anonymous")).startsWith("!");
    }

    @Test
    @DisplayName("passwords somebody has chosen are kept, for both accounts")
    void chosenPasswords() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("pw_chosen");
        migrate(jdbcUrl, "19");
        execute(jdbcUrl, "UPDATE users SET password_hash = '" + CHOSEN + "'");

        migrate(jdbcUrl, null);

        assertThat(hash(jdbcUrl, "admin")).isEqualTo(CHOSEN);
        assertThat(hash(jdbcUrl, "anonymous")).isEqualTo(CHOSEN);
    }

    @Test
    @DisplayName("the hash V2 shipped is retired as well")
    void hashShippedByV2() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("pw_v2");
        migrate(jdbcUrl, "19");
        execute(jdbcUrl, "UPDATE users SET password_hash = '" + SHIPPED_BY_V2 + "'");

        migrate(jdbcUrl, null);

        assertThat(hash(jdbcUrl, "admin")).isEqualTo(PENDING);
        assertThat(hash(jdbcUrl, "anonymous")).startsWith("!");
    }

    private static void migrate(String jdbcUrl, String target) {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl, PostgresTestSupport.USERNAME, PostgresTestSupport.PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false)
                .target(target == null ? MigrationVersion.LATEST : MigrationVersion.fromVersion(target))
                .load();
        assertThat(flyway.migrate().success).isTrue();
    }

    private static String hash(String jdbcUrl, String userId) throws SQLException {
        return query(jdbcUrl, "SELECT password_hash FROM users WHERE user_id = '" + userId + "'");
    }

    private static String query(String jdbcUrl, String sql) throws SQLException {
        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getString(1);
        }
    }

    private static void execute(String jdbcUrl, String sql) throws SQLException {
        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
