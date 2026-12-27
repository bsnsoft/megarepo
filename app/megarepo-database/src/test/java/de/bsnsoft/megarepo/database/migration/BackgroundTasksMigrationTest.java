package de.bsnsoft.megarepo.database.migration;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V24 on a database that is already in use. */
class BackgroundTasksMigrationTest {

    private static String jdbcUrl;

    @BeforeAll
    static void upgrade() throws SQLException {
        jdbcUrl = PostgresTestSupport.freshDatabase("background_tasks");
        migrate("21");
        for (var status : List.of("ACTIVE", "active", "Active", "DISABLED", "disabled", "LOCKED", "locked",
                "CHANGE_PASSWORD", "changepassword", "nonsense", "")) {
            execute("""
                    INSERT INTO users (user_id, first_name, last_name, email, password_hash, status)
                    VALUES ('user:%1$s', 'U', 'U', 'u@x', 'h', '%1$s')""".formatted(status));
        }
        execute("INSERT INTO audit_log (timestamp, action, repository) VALUES (now() - INTERVAL '3 years', 'DOWNLOAD', 'r')");
        execute("UPDATE scheduled_tasks SET current_state = 'RUNNING'");

        migrate(null);
    }

    @Test
    @DisplayName("a status the login does not understand is repaired, all others stay")
    void userStatus() throws SQLException {
        assertThat(query("SELECT user_id || ' -> ' || status FROM users WHERE user_id LIKE 'user:%'"))
                .containsExactlyInAnyOrder(
                        "user:ACTIVE -> ACTIVE", "user:active -> ACTIVE", "user:Active -> ACTIVE",
                        "user:DISABLED -> DISABLED", "user:disabled -> DISABLED",
                        "user:LOCKED -> LOCKED", "user:locked -> LOCKED",
                        "user:CHANGE_PASSWORD -> CHANGE_PASSWORD", "user:changepassword -> CHANGE_PASSWORD",
                        // Could not log in before, and nobody can tell what was meant.
                        "user:nonsense -> DISABLED", "user: -> DISABLED");
    }

    @Test
    @DisplayName("the audit log is not purged in the first 24 hours after the upgrade")
    void auditPurgeWaits() throws SQLException {
        assertThat(query("""
                SELECT enabled AND next_run BETWEEN now() + INTERVAL '23 hours 50 minutes' AND now() + INTERVAL '24 hours'
                FROM scheduled_tasks WHERE type = 'audit.purge'""")).containsExactly("t");
        assertThat(query("SELECT count(*) FROM audit_log")).containsExactly("1");
    }

    @Test
    @DisplayName("no task starts out as running, and the database allows one run per type")
    void taskStates() throws SQLException {
        assertThat(query("SELECT DISTINCT current_state FROM scheduled_tasks")).containsExactly("WAITING");

        execute("INSERT INTO scheduled_tasks (name, type, current_state) VALUES ('one', 'twin', 'RUNNING')");
        execute("INSERT INTO scheduled_tasks (name, type) VALUES ('two', 'twin')");
        assertThatThrownBy(() -> execute("UPDATE scheduled_tasks SET current_state = 'RUNNING' WHERE name = 'two'"))
                .hasMessageContaining("uq_scheduled_tasks_active_type");
        execute("DELETE FROM scheduled_tasks WHERE type = 'twin'");
    }

    private static void migrate(String target) {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl, PostgresTestSupport.USERNAME, PostgresTestSupport.PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false)
                .target(target == null ? MigrationVersion.LATEST : MigrationVersion.fromVersion(target))
                .load();
        assertThat(flyway.migrate().success).isTrue();
    }

    private static List<String> query(String sql) throws SQLException {
        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery(sql)) {
            var values = new ArrayList<String>();
            while (result.next()) {
                values.add(result.getString(1));
            }
            return values;
        }
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
