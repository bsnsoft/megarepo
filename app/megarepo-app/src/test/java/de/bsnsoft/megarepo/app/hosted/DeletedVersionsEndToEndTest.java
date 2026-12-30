package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupTask;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** What the lists of versions say after something has been deleted, for each way to delete. */
class DeletedVersionsEndToEndTest extends HostedRepositoryTestBase {

    private static final Pattern VERSION = Pattern.compile("<version>([^<]+)</version>");

    @Autowired private CleanupTask cleanup;
    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("Maven: a version deleted in the component list, by path or by a policy is not offered any more")
    void mavenListsWhatIsThere() {
        deploy("lists", "1.0", "1.1", "1.2", "1.3");
        assertThat(versions("lists")).containsExactly("1.0", "1.1", "1.2", "1.3");

        assertThat(delete("/api/v1/components/" + component("lists", "1.3")).status()).isEqualTo(204);
        assertThat(versions("lists")).containsExactly("1.0", "1.1", "1.2");
        assertThat(metadata("lists")).contains("<latest>1.2</latest>", "<release>1.2</release>");

        for (String extension : List.of("jar", "pom")) {
            assertThat(delete("/repository/maven-releases/com/acme/lists/1.2/lists-1.2." + extension).status()).isEqualTo(200);
        }
        assertThat(versions("lists")).containsExactly("1.0", "1.1");

        policy("lists-newest", Map.of("retainNVersions", 1, "regex", ".*/lists/.*"));
        cleanup.execute();
        assertThat(versions("lists")).containsExactly("1.1");
        assertThat(get("/repository/maven-releases/com/acme/lists/maven-metadata.xml.sha1").body())
                .isEqualTo(DigestUtils.sha1Hex(metadata("lists")));
        assertThat(get("/repository/maven-public/com/acme/lists/maven-metadata.xml").body())
                .contains("<version>1.1</version>").doesNotContain("<version>1.0</version>");

        assertThat(delete("/api/v1/components/" + component("lists", "1.1")).status()).isEqualTo(204);
        assertThat(get("/repository/maven-releases/com/acme/lists/maven-metadata.xml").status()).isEqualTo(404);
        assertThat(get("/repository/maven-releases/com/acme/lists/maven-metadata.xml.sha1").status()).isEqualTo(404);
    }

    /** Builds with fixed versions do not ask for the list, so it looked as if nobody needed it. */
    @Test
    @DisplayName("Maven: a policy does not delete the list of versions that are still there")
    void cleanupKeepsTheList() {
        deploy("unused", "1.0", "1.1");
        jdbc.update("UPDATE assets SET created_at = now() - INTERVAL '1 year', last_modified = now() - INTERVAL '1 year' "
                + "WHERE path LIKE 'com/acme/unused/%'");
        jdbc.update("UPDATE assets SET last_downloaded = now() WHERE path LIKE 'com/acme/unused/1.1/%'");

        policy("unused-files", Map.of("lastDownloaded", 90, "regex", ".*/unused/.*"));
        cleanup.execute();
        assertThat(versions("unused")).containsExactly("1.1");

        // The list as well, which this test has just read. That is noted in the background.
        await().untilAsserted(() -> assertThat(
                jdbc.update("UPDATE assets SET last_downloaded = NULL WHERE path LIKE 'com/acme/unused/%' "
                        + "AND last_downloaded IS NOT NULL")).isEqualTo(3));
        cleanup.execute();
        cleanup.execute();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assets WHERE path LIKE 'com/acme/unused/%'", Long.class))
                .as("the list goes in the end, too").isZero();
    }

    @Test
    @DisplayName("deleting in the component list is in the audit log, with the name of who did it")
    void deletionsAreRecorded() {
        deploy("recorded", "1.0");
        delete("/api/v1/components/" + component("recorded", "1.0"));
        put("/repository/raw-hosted/recorded.txt", "x");
        delete("/api/v1/assets/" + jdbc.queryForObject("SELECT id FROM assets WHERE path = 'recorded.txt'", String.class));

        await().untilAsserted(() -> assertThat(jdbc.queryForList(
                        "SELECT repository || ' ' || user_id || ' ' || path FROM audit_log "
                                + "WHERE action = 'DELETE' AND path LIKE '%recorded%' ORDER BY id", String.class))
                .containsExactlyInAnyOrder(
                        "maven-releases admin com/acme/recorded/1.0/recorded-1.0.jar",
                        "maven-releases admin com/acme/recorded/1.0/recorded-1.0.pom",
                        "raw-hosted admin recorded.txt"));
    }

    private void deploy(String artifact, String... versions) {
        StringBuilder listed = new StringBuilder();
        for (String version : versions) {
            String base = "/repository/maven-releases/com/acme/" + artifact + "/";
            for (String extension : List.of("jar", "pom")) {
                Response stored = put(base + version + "/" + artifact + "-" + version + "." + extension, "content");
                assertThat(stored.status()).as(stored.body()).isEqualTo(201);
            }
            listed.append("<version>").append(version).append("</version>");
            put(base + "maven-metadata.xml", """
                    <metadata><groupId>com.acme</groupId><artifactId>%s</artifactId><versioning>
                    <latest>%s</latest><release>%s</release><versions>%s</versions>
                    <lastUpdated>20261230120000</lastUpdated></versioning></metadata>
                    """.formatted(artifact, version, version, listed));
        }
    }

    private String metadata(String artifact) {
        return get("/repository/maven-releases/com/acme/" + artifact + "/maven-metadata.xml").body();
    }

    private List<String> versions(String artifact) {
        return VERSION.matcher(metadata(artifact)).results().map((MatchResult match) -> match.group(1)).toList();
    }

    private String component(String name, String version) {
        for (JsonNode item : get("/api/v1/components?repository=maven-releases&filter=" + name).json().path("items")) {
            if (name.equals(item.path("name").asText()) && version.equals(item.path("version").asText())) {
                return item.path("id").asText();
            }
        }
        throw new AssertionError("no component " + name + " " + version);
    }

    private void policy(String name, Map<String, Object> criteria) {
        Response created = postJson("/api/v1/cleanup-policies", Map.of(
                "name", name, "format", "maven2", "criteria", criteria, "repositories", List.of("maven-releases")));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
    }
}
