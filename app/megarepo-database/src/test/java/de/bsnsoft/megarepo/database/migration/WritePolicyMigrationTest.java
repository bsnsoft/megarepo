package de.bsnsoft.megarepo.database.migration;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V23 on an installation whose hosted repositories never had their write policy applied: no
 * repository may start refusing uploads unless somebody asked for it by name.
 */
class WritePolicyMigrationTest {

    @Test
    @DisplayName("repositories without a chosen policy keep accepting every upload")
    void existingRepositoriesKeepTheirBehaviour() throws SQLException {
        String jdbcUrl = PostgresTestSupport.freshDatabase("write_policy_upgrade");
        flyway(jdbcUrl, "19").migrate();

        Map<String, String> before = new LinkedHashMap<>();
        before.put("default", "{}");
        before.put("maven", "{\"maven\": {\"versionPolicy\": \"RELEASE\"}}");
        before.put("flat", "{\"writePolicy\": \"ALLOW_ONCE\"}");
        before.put("nested", "{\"storage\": {\"writePolicy\": \"DENY\", \"strict\": true}}");
        before.put("lower-case", "{\"storage\": {\"writePolicy\": \"allow_once\"}}");
        before.put("both", "{\"writePolicy\": \"DENY\", \"storage\": {\"writePolicy\": \"ALLOW\"}}");
        before.put("unknown", "{\"writePolicy\": \"READ_ONLY\"}");
        before.put("not-a-string", "{\"writePolicy\": {\"a\": 1}, \"storage\": 5}");

        try (Connection connection = PostgresTestSupport.connect(jdbcUrl)) {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO repositories (name, format, type, blob_store_name, attributes) "
                            + "VALUES (?, 'raw', ?, 'default', ?)")) {
                for (var repository : before.entrySet()) {
                    insert(insert, repository.getKey(), "HOSTED", repository.getValue());
                }
                insert(insert, "proxy", "PROXY", "{\"proxy\": {\"remoteUrl\": \"https://example.com/\"}}");
                insert(insert, "group", "GROUP", "{\"group\": {\"memberNames\": []}}");
            }
        }

        flyway(jdbcUrl, "latest").migrate();

        try (Connection connection = PostgresTestSupport.connect(jdbcUrl);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT name, attributes FROM repositories")) {
            Map<String, String> after = new TreeMap<>();
            while (rows.next()) {
                after.put(rows.getString(1), rows.getString(2));
            }
            assertThat(after).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "default", "{\"storage\": {\"writePolicy\": \"ALLOW\"}}",
                    "maven", "{\"maven\": {\"versionPolicy\": \"RELEASE\"}, \"storage\": {\"writePolicy\": \"ALLOW\"}}",
                    "flat", "{\"storage\": {\"writePolicy\": \"ALLOW_ONCE\"}}",
                    "nested", "{\"storage\": {\"strict\": true, \"writePolicy\": \"DENY\"}}",
                    "lower-case", "{\"storage\": {\"writePolicy\": \"ALLOW_ONCE\"}}",
                    "both", "{\"storage\": {\"writePolicy\": \"ALLOW\"}}",
                    "unknown", "{\"storage\": {\"writePolicy\": \"ALLOW\"}}",
                    "not-a-string", "{\"storage\": {\"writePolicy\": \"ALLOW\"}}",
                    "proxy", "{\"proxy\": {\"remoteUrl\": \"https://example.com/\"}}",
                    "group", "{\"group\": {\"memberNames\": []}}"));
        }
    }

    private static void insert(PreparedStatement insert, String name, String type, String attributes)
            throws SQLException {
        insert.setString(1, name);
        insert.setString(2, type);
        insert.setString(3, attributes);
        insert.executeUpdate();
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
