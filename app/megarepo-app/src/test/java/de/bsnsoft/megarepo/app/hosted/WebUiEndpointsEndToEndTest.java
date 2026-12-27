package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** What the web UI asks the server for: whether the answers are complete and true. */
class WebUiEndpointsEndToEndTest extends HostedRepositoryTestBase {

    private static final String MANIFEST_TYPE = "application/vnd.oci.image.manifest.v1+json";

    @Autowired
    private JdbcTemplate jdbc;

    /**
     * It used to look at the first 50 components of each repository and filter those, so in any
     * repository of a normal size most of the artifacts could not be found.
     */
    @Test
    @DisplayName("the search finds every component, page by page")
    void searchFindsEverything() {
        givenRepository("search-raw", "raw", "HOSTED", Map.of());
        givenComponents("search-raw", "com.example.search", "library-%03d", 130);
        givenComponents("search-raw", "com.example.other", "needle", 1);

        assertThat(search("q=needle")).singleElement()
                .satisfies(found -> assertThat(found.path("group").asText()).isEqualTo("com.example.other"));

        var first = get("/api/v1/search?q=example.search").json();
        assertThat(first.path("total").asInt()).isEqualTo(130);
        var names = new ArrayList<String>();
        for (var page = first; ; page = get("/api/v1/search?q=example.search&continuationToken="
                + page.path("continuationToken").asText()).json()) {
            page.path("items").forEach(item -> names.add(item.path("name").asText()));
            if (page.path("continuationToken").isNull()) {
                break;
            }
        }
        assertThat(names).hasSize(130).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("coordinates can be pasted, and a group is searched through its members")
    void searchUnderstandsCoordinates() {
        givenRepository("search-maven", "maven2", "HOSTED", Map.of());
        givenRepository("search-group", "maven2", "GROUP", Map.of("group", Map.of("memberNames", List.of("search-maven"))));
        givenComponent("search-maven", "org.coordinates", "lib_a", "1.0");
        givenComponent("search-maven", "org.coordinates", "lib_a", "2.0");
        givenComponent("search-maven", "org.coordinates", "libxa", "1.0");

        assertThat(search("q=org.coordinates:LIB_A:2.0")).hasSize(1);
        assertThat(search("q=org.coordinates&name=lib_a")).hasSize(2);
        assertThat(search("q=org.coordinates&repository=search-group")).hasSize(3);
        assertThat(search("q=org.coordinates&repository=npm-hosted")).isEmpty();
        assertThat(search("q=org.coordinates&format=npm")).isEmpty();
        assertThat(search("q=org.coordinates&version=1.0")).hasSize(2);
    }

    /** Sorted by name alone, versions of one component moved between pages from request to request. */
    @Test
    @DisplayName("the component list is complete across pages and says how many there are")
    void componentListPages() {
        givenRepository("list-raw", "raw", "HOSTED", Map.of());
        for (int i = 0; i < 120; i++) {
            givenComponent("list-raw", "g", "same-name", "1." + i);
        }

        var versions = new HashSet<String>();
        var page = get("/api/v1/components?repository=list-raw").json();
        assertThat(page.path("total").asInt()).isEqualTo(120);
        assertThat(page.path("items").get(0).path("version").asText()).as("newest first").isEqualTo("1.119");
        while (true) {
            page.path("items").forEach(item -> versions.add(item.path("version").asText()));
            if (page.path("continuationToken").isNull()) {
                break;
            }
            page = get("/api/v1/components?repository=list-raw&continuationToken="
                    + page.path("continuationToken").asText()).json();
        }
        assertThat(versions).hasSize(120);
    }

    @Test
    @DisplayName("an image shows its manifest and layers, and deleting it deletes the tag")
    void dockerImages() throws Exception {
        givenRepository("ui-images", "docker", "HOSTED", Map.of());
        String config = pushBlob("ui-images", "team/app", "{}");
        String layer = pushBlob("ui-images", "team/app", "the layer");
        for (String tag : List.of("1.0", "latest")) {
            var manifest = """
                    {"schemaVersion":2,"mediaType":"%s",
                     "config":{"mediaType":"application/vnd.oci.image.config.v1+json","digest":"%s","size":2},
                     "layers":[{"mediaType":"application/vnd.oci.image.layer.v1.tar","digest":"%s","size":9}]}
                    """.formatted(MANIFEST_TYPE, config, layer);
            assertThat(put("/repository/ui-images/v2/team/app/manifests/" + tag, manifest,
                    "Content-Type", MANIFEST_TYPE).status()).isEqualTo(201);
        }

        var images = get("/api/v1/components?repository=ui-images").json().path("items");
        assertThat(images).hasSize(2).allSatisfy(image ->
                assertThat(image.path("assets")).singleElement().satisfies(manifest ->
                        assertThat(manifest.path("path").asText()).startsWith("v2/team/app/manifests/")));

        var image = StreamSupport.stream(images.spliterator(), false)
                .filter(item -> item.path("version").asText().equals("1.0")).findFirst().orElseThrow();
        var path = "/api/v1/components/" + image.path("id").asText();
        assertThat(get(path).json().path("assets")).extracting(asset -> asset.path("path").asText()).containsExactly(
                "v2/team/app/manifests/1.0", "v2/team/app/blobs/" + config, "v2/team/app/blobs/" + layer);

        assertThat(delete(path).status()).isEqualTo(204);

        assertThat(get("/repository/ui-images/v2/team/app/manifests/1.0").status()).isEqualTo(404);
        assertThat(get("/repository/ui-images/v2/team/app/manifests/latest").status()).isEqualTo(200);
        assertThat(get("/repository/ui-images/v2/team/app/blobs/" + layer).status()).isEqualTo(200);

        // And the other way round: what clients delete is gone from the list.
        assertThat(delete("/repository/ui-images/v2/team/app/manifests/latest").status()).isEqualTo(202);
        assertThat(get("/api/v1/components?repository=ui-images").json().path("items")).isEmpty();
    }

    @Test
    @DisplayName("an upload says which component it has become")
    void uploads() {
        var packages = Map.of(
                "maven2", new Object[] {"ui-lib-1.0.jar", "ui-lib"},
                "npm", new Object[] {"ui-lib-1.0.0.tgz", "ui-lib"},
                "nuget", new Object[] {"Ui.Lib.1.0.0.nupkg", "Ui.Lib"},
                "pypi", new Object[] {"ui_lib-1.0-py3-none-any.whl", "ui-lib"},
                "raw", new Object[] {"notes.txt", "notes.txt"});
        packages.forEach((format, expected) -> {
            givenRepository("ui-upload-" + format, format, "HOSTED", Map.of());
            var fields = new java.util.LinkedHashMap<String, Object>();
            if (format.equals("maven2")) {
                fields.putAll(Map.of("groupId", "org.ui", "artifactId", "ui-lib", "version", "1.0", "generatePom", "true"));
            }
            fields.put("file", switch (format) {
                case "npm" -> tarball(Map.of("name", "ui-lib", "version", "1.0.0"));
                case "nuget" -> nupkg("Ui.Lib", "1.0.0");
                default -> "content".getBytes(StandardCharsets.UTF_8);
            });
            var uploaded = postForm(
                    "/api/v1/components/upload?repository=ui-upload-" + format, (String) expected[0], fields);
            assertThat(uploaded.status()).as(uploaded.body()).isEqualTo(201);

            var component = get("/api/v1/components/" + uploaded.json().path("componentId").asText());
            assertThat(component.status()).as(format + " " + uploaded.body()).isEqualTo(200);
            assertThat(component.json().path("name").asText()).isEqualToIgnoringCase((String) expected[1]);
        });
    }

    /** The UI sends back what it has read. The setting was not in there, so saving the members dropped it. */
    @Test
    @DisplayName("changing the members of a group keeps the one that takes its uploads")
    void groupMembers() {
        givenRepository("group-a", "raw", "HOSTED", Map.of());
        givenRepository("group-b", "raw", "HOSTED", Map.of());
        givenRepository("writable-group", "raw", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("group-a"), "writableMember", "group-a")));

        assertThat(putJson("/api/v1/repositories/writable-group/members", List.of("group-b", "group-a")).status())
                .isEqualTo(200);

        var group = get("/api/v1/repositories/writable-group").json().path("attributes").path("group");
        assertThat(group.path("memberNames")).extracting(JsonNode::asText).containsExactly("group-b", "group-a");
        assertThat(group.path("writableMember").asText()).isEqualTo("group-a");
        assertThat(put("/repository/writable-group/via-group.txt", "content").status()).isEqualTo(201);
        assertThat(get("/repository/group-a/via-group.txt").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("the filters of the audit log apply together, also with an open end")
    void auditFilters() {
        givenRepository("audited", "raw", "HOSTED", Map.of());
        put("/repository/audited/docs/a_file.txt", "content");
        get("/repository/audited/docs/a_file.txt");
        delete("/repository/audited/docs/a_file.txt");
        await().atMost(Duration.ofSeconds(20)).until(() -> audit("repository=audited").size() == 3);

        assertThat(audit("repository=audited&user=admin&action=DELETE")).hasSize(1);
        assertThat(audit("repository=audited&user=nobody")).isEmpty();
        assertThat(audit("repository=audited&path=DOCS/a_f")).hasSize(3);
        assertThat(audit("repository=audited&path=aXfile")).isEmpty();
        assertThat(audit("repository=audited&from=2000-01-01T00:00:00Z")).hasSize(3);
        assertThat(audit("repository=audited&from=2999-01-01T00:00:00Z")).isEmpty();
        assertThat(audit("repository=audited&to=2000-01-01T00:00:00Z")).isEmpty();
    }

    /** Nothing could tell a policy where to apply, so none ever deleted anything. */
    @Test
    @DisplayName("a cleanup policy deletes in the repositories it was given, and nowhere else")
    void cleanupPolicies() {
        for (String repository : List.of("cleaned", "untouched", "unknown-criterion")) {
            givenRepository(repository, "raw", "HOSTED", Map.of());
            put("/repository/" + repository + "/old/file.txt", "content");
            put("/repository/" + repository + "/new/file.txt", "content");
        }
        var policy = postJson("/api/v1/cleanup-policies", Map.of(
                "name", "ui-old", "criteria", Map.of("regex", "old/.*"), "repositories", List.of("cleaned")));
        assertThat(policy.status()).isEqualTo(201);
        assertThat(policy.json().path("repositories")).extracting(JsonNode::asText).containsExactly("cleaned");
        // What Nexus calls it. Ignoring the name would leave a policy that matches every file.
        var foreign = postJson("/api/v1/cleanup-policies", Map.of(
                "name", "ui-foreign", "criteria", Map.of("lastDownloadedDays", 30),
                "repositories", List.of("unknown-criterion")));
        assertThat(foreign.json().path("unknownCriteria")).extracting(JsonNode::asText)
                .containsExactly("lastDownloadedDays");

        var task = StreamSupport.stream(get("/api/v1/tasks").json().spliterator(), false)
                .filter(item -> item.path("type").asText().equals("repository.cleanup")).findFirst().orElseThrow();
        assertThat(send("POST", "/api/v1/tasks/" + task.path("id").asText() + "/run").status()).isEqualTo(204);

        await().atMost(Duration.ofSeconds(20))
                .until(() -> get("/repository/cleaned/old/file.txt").status() == 404);
        await().atMost(Duration.ofSeconds(20)).until(() ->
                "OK".equals(get("/api/v1/tasks/" + task.path("id").asText()).json().path("lastRunResult").asText()));
        assertThat(get("/repository/cleaned/new/file.txt").status()).isEqualTo(200);
        assertThat(get("/api/v1/components?repository=cleaned").json().path("items")).singleElement()
                .satisfies(left -> assertThat(left.path("group").asText()).isEqualTo("new"));
        assertThat(get("/repository/untouched/old/file.txt").status()).isEqualTo(200);
        assertThat(get("/repository/unknown-criterion/old/file.txt").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("a schedule that cannot be read is refused, and a new one takes effect at once")
    void taskSchedules() {
        Map<String, Object> task = Map.of("name", "ui task", "type", "blobstore.compact", "enabled", true);
        var refused = postJson("/api/v1/tasks", with(task, "cronExpression", "every day"));
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.json().path("message").asText()).contains("every day", "0 0 3 * * ?");

        var created = postJson("/api/v1/tasks", with(task, "cronExpression", "0 0 3 * * ?")).json();
        var path = "/api/v1/tasks/" + created.path("id").asText();
        assertThat(putJson(path, Map.of("name", "ui task", "cronExpression", "nonsense", "enabled", true)).status())
                .isEqualTo(400);

        var changed = putJson(path, Map.of("name", "renamed", "cronExpression", "0 30 4 * * ?", "enabled", true));
        assertThat(changed.json().path("name").asText()).isEqualTo("renamed");
        assertThat(changed.json().path("nextRun").asText()).contains("T04:30:00");

        var disabled = putJson(path, Map.of("name", "renamed", "cronExpression", "0 30 4 * * ?", "enabled", false));
        assertThat(disabled.json().path("enabled").asBoolean()).isFalse();
        assertThat(disabled.json().path("nextRun").isNull()).isTrue();

        assertThat(delete(path).status()).isEqualTo(204);
    }

    @Test
    @DisplayName("an upstream that fails is reported until it answers again")
    void upstreams() throws Exception {
        var status = new AtomicInteger(503);
        var upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        upstream.createContext("/", exchange -> {
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        upstream.start();
        try {
            jdbc.update("""
                    INSERT INTO repositories (name, format, type, blob_store_name, attributes)
                    VALUES ('ui-proxy', 'raw', 'PROXY', 'default', CAST(? AS jsonb))
                    """, "{\"proxy\": {\"remoteUrl\": \"http://user:secret@127.0.0.1:%d/files\"}}"
                    .formatted(upstream.getAddress().getPort()));
            assertThat(upstream("ui-proxy").path("state").asText()).isEqualTo("UNKNOWN");

            get("/repository/ui-proxy/a.txt");
            assertThat(upstream("ui-proxy").path("state").asText()).isEqualTo("FAILING");
            assertThat(upstream("ui-proxy").path("problem").asText()).contains("HTTP 503");
            assertThat(upstream("ui-proxy").toString()).doesNotContain("secret");

            // A file the upstream does not have is no problem of the upstream.
            status.set(404);
            var checked = send("POST", "/api/v1/admin/upstreams/ui-proxy/check").json();
            assertThat(checked.path("state").asText()).isEqualTo("OK");
            assertThat(checked.path("problem").isNull()).isTrue();
        } finally {
            upstream.stop(0);
        }
        assertThat(send("POST", "/api/v1/admin/upstreams/ui-proxy/check").json().path("state").asText())
                .isEqualTo("FAILING");
        assertThat(send("POST", "/api/v1/admin/upstreams/npm-hosted/check").status()).isEqualTo(400);
    }

    @Test
    @DisplayName("a blob store shows the disk it is on and who uses it")
    void blobStores() {
        var store = StreamSupport.stream(get("/api/v1/blobstores").json().spliterator(), false)
                .filter(item -> item.path("name").asText().equals("raw-hosted")).findFirst().orElseThrow();
        assertThat(store.path("capacityInBytes").asLong())
                .isGreaterThanOrEqualTo(store.path("availableSpaceInBytes").asLong()).isPositive();
        assertThat(store.path("repositories")).extracting(JsonNode::asText).contains("raw-hosted");

        var refused = delete("/api/v1/blobstores/raw-hosted");
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().path("message").asText()).contains("raw-hosted");
    }

    @Test
    @DisplayName("Docker clients reach the configured repository")
    void dockerRegistry() {
        assertThat(get("/api/v1/docker/registry").json().path("defaultRepository").asText())
                .isEqualTo("docker-hosted");
    }

    // ---------------------------------------------------------------- helpers

    private void givenRepository(String name, String format, String type, Map<String, Object> attributes) {
        var created = createRepository(name, format, type, attributes);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
    }

    private void givenComponents(String repository, String group, String name, int count) {
        for (int i = 0; i < count; i++) {
            givenComponent(repository, group, name.formatted(i), "1.0");
        }
    }

    private void givenComponent(String repository, String group, String name, String version) {
        jdbc.update("""
                INSERT INTO components (repository_id, format, namespace, name, version, attributes, created_at, updated_at)
                SELECT id, format, ?, ?, ?, '{}', clock_timestamp(), clock_timestamp()
                FROM repositories WHERE name = ?
                """, group, name, version, repository);
    }

    private String pushBlob(String repository, String image, String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        var digest = "sha256:" + java.util.HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        var pushed = post("/repository/" + repository + "/v2/" + image + "/blobs/uploads/?digest=" + digest, content,
                "Content-Type", "application/octet-stream");
        assertThat(pushed.status()).as(pushed.body()).isEqualTo(201);
        return digest;
    }

    private List<JsonNode> search(String query) {
        return items(get("/api/v1/search?" + query));
    }

    private List<JsonNode> audit(String query) {
        return items(get("/api/v1/audit?" + query));
    }

    private JsonNode upstream(String repository) {
        return StreamSupport.stream(get("/api/v1/admin/upstreams").json().spliterator(), false)
                .filter(item -> item.path("repository").asText().equals(repository)).findFirst().orElseThrow();
    }

    private Response send(String method, String path) {
        return method.equals("POST") ? post(path, "") : get(path);
    }

    private static List<JsonNode> items(Response response) {
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return StreamSupport.stream(response.json().path("items").spliterator(), false).toList();
    }

    private static Map<String, Object> with(Map<String, Object> map, String key, Object value) {
        var copy = new java.util.HashMap<>(map);
        copy.put(key, value);
        return copy;
    }
}
