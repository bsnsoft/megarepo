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

/** V26 on a database that is already in use, and on a new one. */
class CompanyNetworkMigrationTest {

    private static String existing;
    private static String fresh;

    @BeforeAll
    static void upgrade() throws SQLException {
        existing = PostgresTestSupport.freshDatabase("company_network");
        migrate(existing, "25");
        execute("INSERT INTO blob_stores (name, type, config) VALUES ('files', 'File', '{\"path\": \"x\"}'),"
                + " ('bucket', 'S3', '{\"bucket\": \"b\"}')");
        proxy("central", "{\"remoteUrl\": \"https://repo1.maven.org/maven2/\"}");
        proxy("central-again", "{\"remoteUrl\": \"https://REPO1.maven.org/other/\"}");
        proxy("internal", "{\"remoteUrl\": \"http://user:pw@nexus.corp:8081/repository/x\","
                + " \"httpProxy\": {\"host\": \" Proxy.corp \", \"port\": 3128}}");
        proxy("local", "{\"remoteUrl\": \"http://10.1.2.3:8081/\", \"httpProxy\": {\"host\": \"127.0.0.1\", \"port\": \"3129\"}}");
        proxy("ipv6", "{\"remoteUrl\": \"http://[fd00::5]:8081/\", \"httpProxy\": {\"host\": \"\", \"port\": 1}}");
        proxy("default-upstream", "{}");
        execute("INSERT INTO repositories (name, format, type, blob_store_name, attributes) VALUES"
                + " ('hosted', 'raw', 'HOSTED', 'files', '{}')");
        execute("INSERT INTO ssl_certificates (pem, fingerprint) VALUES ('old', 'AA')");
        proxy("assigned", "{\"remoteUrl\": \"https://repo1.maven.org/x\", \"routingRule\": \"old\"}");
        execute("INSERT INTO routing_rules (name, mode, matchers) VALUES ('old', 'BLOCK', '{\"patterns\": [\".*\"]}')");
        execute("INSERT INTO users (user_id, first_name, last_name, email, password_hash, source) VALUES"
                + " ('jdoe', 'J', 'D', 'j@example.com', 'x', 'ldap'), ('local', 'L', 'D', 'l@example.com', 'x', 'default')");
        execute("INSERT INTO user_roles (user_id, role_id) VALUES"
                + " ('jdoe', 'nx-admin'), ('jdoe', 'nx-viewer'), ('local', 'nx-admin')");
        migrate(existing, null);

        fresh = PostgresTestSupport.freshDatabase("company_network_new");
        migrate(fresh, null);
    }

    @Test
    @DisplayName("certificates that never had an effect are not trusted, new ones are")
    void certificates() throws SQLException {
        execute("INSERT INTO ssl_certificates (pem, fingerprint) VALUES ('new', 'BB')");

        assertThat(query(existing, "SELECT fingerprint || trusted FROM ssl_certificates ORDER BY 1"))
                .containsExactly("AAfalse", "BBtrue");
    }

    @Test
    @DisplayName("the upstreams and proxies of existing repositories are noted")
    void upstreams() throws SQLException {
        assertThat(query(existing, "SELECT unnest(string_to_array(upstreams_to_check, ',')) FROM network_settings"))
                .containsExactlyInAnyOrder("repo1.maven.org", "nexus.corp", "10.1.2.3", "[fd00::5]");
        assertThat(query(existing, "SELECT unnest(string_to_array(approved_http_proxies, ',')) FROM network_settings"))
                .containsExactlyInAnyOrder("proxy.corp:3128", "127.0.0.1:3129");
        assertThat(query(existing, "SELECT least(take_upstreams_until, take_proxies_until) > now()"
                + " + INTERVAL '13 days' FROM network_settings"))
                .containsExactly("t");
        assertThat(query(existing, "SELECT allowed_private_networks || trusted_proxies FROM network_settings"))
                .containsExactly("");
    }

    @Test
    @DisplayName("a new installation takes nothing over")
    void newInstallation() throws SQLException {
        assertThat(query(fresh, "SELECT upstreams_to_check || approved_http_proxies || COALESCE(take_upstreams_until::text, take_proxies_until::text, 'never')"
                + " FROM network_settings")).containsExactly("never");
    }

    @Test
    @DisplayName("existing S3 blob stores stay without the outbound proxy")
    void blobStores() throws SQLException {
        assertThat(query(existing, "SELECT name || ' ' || (config ->> 'useOutboundProxy') FROM blob_stores"
                + " WHERE config ? 'useOutboundProxy'")).containsExactly("bucket false");
        assertThat(query(existing, "SELECT config ->> 'bucket' FROM blob_stores WHERE name = 'bucket'"))
                .containsExactly("b");
    }

    @Test
    @DisplayName("an existing routing rule stays, and no repository uses it")
    void routingRules() throws SQLException {
        assertThat(query(existing, "SELECT name FROM routing_rules")).containsExactly("old");
        assertThat(query(existing, "SELECT attributes::text FROM repositories WHERE name = 'assigned'"))
                .containsExactly("{\"proxy\": {\"remoteUrl\": \"https://repo1.maven.org/x\"}}");
    }

    @Test
    @DisplayName("LDAP accounts keep their roles, of which nobody knows yet where they came from")
    void directoryRoles() throws SQLException {
        assertThat(query(existing, "SELECT role_id FROM user_roles WHERE user_id = 'jdoe' ORDER BY 1"))
                .containsExactly("nx-admin", "nx-viewer");
        assertThat(query(existing, "SELECT user_id || ' ' || role_id || ' ' || confirmed FROM directory_roles ORDER BY 1"))
                .containsExactly("jdoe nx-admin false", "jdoe nx-viewer false");
    }

    private static void proxy(String name, String settings) throws SQLException {
        execute("INSERT INTO repositories (name, format, type, blob_store_name, attributes) VALUES"
                + " ('%s', 'maven2', 'PROXY', 'files', '{\"proxy\": %s}')".formatted(name, settings));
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

    private static List<String> query(String jdbcUrl, String sql) throws SQLException {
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
        try (Connection connection = PostgresTestSupport.connect(existing);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
