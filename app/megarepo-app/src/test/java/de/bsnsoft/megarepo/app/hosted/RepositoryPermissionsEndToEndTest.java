package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Permissions per repository, on the whole application: what the filter chain cannot know (is
 * something replaced, what is in a list, what does a body ask for) and what an administrator
 * does with them.
 */
class RepositoryPermissionsEndToEndTest extends HostedRepositoryTestBase {

    private static final String PASSWORD = "permissions-end-to-end";

    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private UserJpaRepository users;

    @AfterEach
    void enforcedAgain() {
        putJson("/api/v1/security/repository-permissions", Map.of("enforced", true));
    }

    @Test
    @DisplayName("a new installation enforces permissions and has the roles for the usual cases")
    void newInstallation() {
        JsonNode settings = get("/api/v1/security/repository-permissions").json();
        assertThat(settings.path("enforced").asBoolean()).isTrue();

        assertThat(get("/api/v1/security/roles").json().findValuesAsText("id"))
                .contains("nx-admin", "nx-anonymous", "nx-viewer", "nx-publisher", "nx-repository-manager");
    }

    /** The user and the calls of docs/admin-guide.md. */
    @Test
    @DisplayName("the CI user of the admin guide publishes, replaces and reads, and no more")
    void ciUser() {
        createHosted("ci-files", "raw", Map.of());
        createUser("deployer", "nx-publisher");

        assertThat(as("deployer", "PUT", "/repository/ci-files/a.txt", "1").status()).isEqualTo(201);
        assertThat(as("deployer", "PUT", "/repository/ci-files/a.txt", "2").status()).isEqualTo(201);
        assertThat(upload("deployer", "ci-files", "b.txt").status()).isEqualTo(201);
        assertThat(as("deployer", "GET", "/repository/ci-files/a.txt", null).body()).isEqualTo("2");
        assertThat(as("deployer", "DELETE", "/repository/ci-files/a.txt", null).status()).isEqualTo(403);
        assertThat(createRepositoryAs("deployer", "ci-new", "raw", "HOSTED", Map.of()).status()).isEqualTo(403);
        assertThat(as("deployer", "GET", "/api/v1/audit", null).status()).isEqualTo(403);
    }

    @Test
    @DisplayName("a role for one repository: the others are neither usable nor visible")
    void oneRepository() {
        createHosted("team-a", "raw", Map.of());
        createHosted("team-b", "raw", Map.of());
        put("/repository/team-a/lib/shared-name.txt", "a");
        put("/repository/team-b/lib/shared-name.txt", "b");
        createRole("team-a", "nx-repository-view-raw-team-a-*");
        createUser("alice", "team-a");

        assertThat(as("alice", "PUT", "/repository/team-a/new.txt", "x").status()).isEqualTo(201);
        assertThat(as("alice", "GET", "/repository/team-b/lib/shared-name.txt", null).status()).isEqualTo(403);
        assertThat(as("alice", "PUT", "/repository/team-b/new.txt", "x").status()).isEqualTo(403);
        assertThat(upload("alice", "team-b", "new.txt").status()).isEqualTo(403);
        assertThat(get("/repository/team-b/new.txt").status()).isEqualTo(404);

        assertThat(as("alice", "GET", "/api/v1/repositories", null).json().findValuesAsText("name"))
                .containsExactly("team-a");
        assertThat(as("alice", "GET", "/api/v1/search?q=shared-name", null).json().path("items")
                        .findValuesAsText("repository"))
                .isNotEmpty()
                .containsOnly("team-a");
        assertThat(as("alice", "GET", "/api/v1/search?repository=team-b", null).json().path("items")).isEmpty();
        Response metrics = as("alice", "GET", "/api/v1/metrics", null);
        assertThat(metrics.json().path("repositories").findValuesAsText("name")).containsExactly("team-a");
        assertThat(metrics.json().path("totals").path("repositories").asInt()).isEqualTo(1);
        assertThat(metrics.body()).doesNotContain("team-b", "maven-releases");

        String theirs = componentId("team-b");
        assertThat(as("alice", "GET", "/api/v1/components/" + theirs, null).status()).isEqualTo(403);
        assertThat(as("alice", "DELETE", "/api/v1/components/" + theirs, null).status()).isEqualTo(403);
        assertThat(as("alice", "DELETE", "/api/v1/components/" + componentId("team-a"), null).status()).isEqualTo(204);
    }

    /** The restriction is a list of repositories in the query, and an empty one must not mean "all". */
    @Test
    @DisplayName("whoever may read no repository finds nothing, whatever they search for")
    void searchWithoutAnyRepository() {
        createHosted("unseen", "raw", Map.of());
        put("/repository/unseen/secret/plan.txt", "x");
        createRole("no-repository", "nx-metrics-all");
        createUser("nobody", "no-repository");
        assertThat(as("nobody", "GET", "/api/v1/repositories", null).json()).isEmpty();

        for (String query : List.of(
                "", "q=plan", "format=raw", "group=secret", "name=plan.txt", "version=1", "repository=unseen",
                "q=plan&repository=unseen&format=raw&group=secret&name=plan.txt&version=1")) {
            assertThat(get("/api/v1/search?" + query).json().path("total").asInt()).as(query).isPositive();

            Response answer = as("nobody", "GET", "/api/v1/search?" + query, null);
            assertThat(answer.status()).as(query).isEqualTo(200);
            assertThat(answer.json().path("items")).as(query).isEmpty();
            assertThat(answer.json().path("total").asInt(-1)).as(query).isZero();
            assertThat(answer.json().path("continuationToken").isNull()).as(query).isTrue();
        }
    }

    @Test
    @DisplayName("lists are cut to pages after what the caller may not see is left out")
    void pages() {
        createHosted("aaa-hidden", "raw", Map.of());
        createHosted("aab-visible", "raw", Map.of());
        for (int i = 0; i < 60; i++) {
            put("/repository/aaa-hidden/page/hidden-%02d.txt".formatted(i), "x");
            put("/repository/aab-visible/page/visible-%02d.txt".formatted(i), "x");
        }
        createRole("pages", "nx-repository-view-raw-aab-visible-browse");
        createUser("paul", "pages");

        assertThat(as("paul", "GET", "/api/v1/search?format=raw", null).json().path("items")).hasSize(50);

        List<String> names = new ArrayList<>();
        String token = "";
        do {
            JsonNode page = as("paul", "GET", "/api/v1/components?repository=aab-visible" + token, null).json();
            page.path("items").forEach(item -> names.add(item.path("name").asText()));
            token = page.path("continuationToken").isTextual()
                    ? "&continuationToken=" + page.path("continuationToken").asText()
                    : null;
        } while (token != null);
        assertThat(names).hasSize(60).doesNotHaveDuplicates().allMatch(name -> name.contains("visible"));
    }

    @Test
    @DisplayName("whoever may read a group reads its members through it, without learning their names")
    void groupOnly() {
        createHosted("secret-member", "raw", Map.of());
        put("/repository/secret-member/dir/in-the-group.txt", "content");
        createRepository("public-group", "raw", "GROUP", Map.of("memberNames", List.of("secret-member")));
        createRole("group-reader", "nx-repository-view-raw-public-group-browse", "nx-repository-view-raw-public-group-read");
        createUser("greta", "group-reader");

        assertThat(as("greta", "GET", "/repository/public-group/dir/in-the-group.txt", null).body()).isEqualTo("content");
        assertThat(as("greta", "GET", "/repository/secret-member/dir/in-the-group.txt", null).status()).isEqualTo(403);

        String component = componentId("secret-member");
        for (String path : List.of("/api/v1/repositories", "/api/v1/repositories/public-group",
                "/api/v1/repositories/public-group/members", "/api/v1/components?repository=public-group",
                "/api/v1/components/" + component, "/api/v1/search?q=in-the-group")) {
            Response response = as("greta", "GET", path, null);
            assertThat(response.status()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).doesNotContain("secret-member");
        }
        String download = as("greta", "GET", "/api/v1/components/" + component, null)
                .json().path("assets").path(0).path("downloadUrl").asText();
        assertThat(as("greta", "GET", download, null).body()).as(download).isEqualTo("content");

        assertThat(get("/api/v1/components/" + component).json().path("repository").asText())
                .as("an administrator sees where it is")
                .isEqualTo("secret-member");
    }

    @Test
    @DisplayName("a group in a group: lists and search show what the outer group delivers, and nothing else")
    void nestedGroups() {
        createHosted("nested-hosted", "raw", Map.of());
        createHosted("nested-offline", "raw", Map.of());
        put("/repository/nested-hosted/dir/nested-online.txt", "content");
        put("/repository/nested-offline/dir/nested-gone.txt", "content");
        createRepository("inner-group", "raw", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("nested-hosted", "nested-offline"), "writableMember", "nested-hosted")));
        createRepository("outer-group", "raw", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("inner-group"), "writableMember", "inner-group")));
        String online = componentId("nested-hosted");
        String offline = componentId("nested-offline");
        assertThat(putJson("/api/v1/repositories/nested-offline", Map.of("online", false, "attributes", Map.of()))
                        .status())
                .isEqualTo(200);
        createRole("outer-reader", "nx-repository-view-raw-outer-group-browse",
                "nx-repository-view-raw-outer-group-read", "nx-repository-view-raw-outer-group-add");
        createUser("olga", "outer-reader");

        assertThat(as("olga", "GET", "/repository/outer-group/dir/nested-online.txt", null).body()).isEqualTo("content");
        assertThat(as("olga", "GET", "/repository/outer-group/dir/nested-gone.txt", null).status()).isEqualTo(404);
        for (String inside : List.of("inner-group", "nested-hosted")) {
            assertThat(as("olga", "GET", "/repository/" + inside + "/dir/nested-online.txt", null).status())
                    .as(inside).isEqualTo(403);
        }

        for (String list : List.of("/api/v1/components?repository=outer-group", "/api/v1/search?q=nested-")) {
            JsonNode items = as("olga", "GET", list, null).json().path("items");
            assertThat(items).as(list).hasSize(1);
            assertThat(items.path(0).path("id").asText()).as(list).isEqualTo(online);
            assertThat(items.path(0).path("repository").asText()).as(list).isEqualTo("outer-group");
        }
        assertThat(as("olga", "GET", "/api/v1/components/" + online, null).status()).isEqualTo(200);
        assertThat(as("olga", "GET", "/api/v1/components/" + offline, null).status()).isEqualTo(403);
        for (String path : List.of("/api/v1/repositories", "/api/v1/repositories/outer-group",
                "/api/v1/repositories/outer-group/members")) {
            assertThat(as("olga", "GET", path, null).body()).as(path).doesNotContain("inner-group", "nested-");
        }

        assertThat(as("olga", "PUT", "/repository/outer-group/new.txt", "1").status()).isEqualTo(201);
        assertThat(get("/repository/nested-hosted/new.txt").body()).isEqualTo("1");
        assertThat(as("olga", "PUT", "/repository/outer-group/new.txt", "2").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("add without edit: publishing yes, replacing no, in every format and on every way")
    void addOnly() {
        for (String format : List.of("raw", "maven2", "npm", "docker")) {
            createHosted("add-" + format, format, Map.of("writePolicy", "ALLOW"));
        }
        createRole("adder", "nx-repository-view-*-*-add", "nx-repository-view-*-*-read");
        createUser("adam", "adder");

        assertThat(as("adam", "PUT", "/repository/add-raw/a.txt", "1").status()).isEqualTo(201);
        Response refused = as("adam", "PUT", "/repository/add-raw/a.txt", "2");
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.json().path("detail").asText()).contains("'add-raw'", "'edit'", "a.txt");
        assertThat(get("/repository/add-raw/a.txt").body()).isEqualTo("1");
        assertThat(upload("adam", "add-raw", "b.txt").status()).isEqualTo(201);
        Response refusedUpload = upload("adam", "add-raw", "b.txt");
        assertThat(refusedUpload.status()).isEqualTo(403);
        assertThat(refusedUpload.json().path("message").asText()).contains("'edit'");

        // Snapshots and metadata are written again with every deployment.
        String maven = "/repository/add-maven2/org/example/lib/";
        assertThat(as("adam", "PUT", maven + "1.0/lib-1.0.pom", pom("1.0")).status()).isEqualTo(201);
        assertThat(as("adam", "PUT", maven + "1.0/lib-1.0.pom", pom("1.0")).status()).isEqualTo(403);
        for (int i = 0; i < 2; i++) {
            assertThat(as("adam", "PUT", maven + "maven-metadata.xml", "<metadata/>").status()).isIn(200, 201);
        }

        assertThat(as("adam", "PUT", "/repository/add-npm/pkg", npmDocument("1.0.0")).status()).isEqualTo(201);
        assertThat(as("adam", "PUT", "/repository/add-npm/pkg", npmDocument("1.1.0")).status()).isEqualTo(201);
        assertThat(as("adam", "PUT", "/repository/add-npm/pkg", npmDocument("1.0.0")).status()).isEqualTo(403);
        assertThat(as("adam", "PUT", "/repository/add-npm/-/package/pkg/dist-tags/beta", "\"1.0.0\"").status())
                .isEqualTo(403);

        String tag = "/repository/add-docker/v2/app/manifests/1.0";
        assertThat(as("adam", "PUT", tag, manifest("one")).status()).isEqualTo(201);
        assertThat(as("adam", "PUT", tag, manifest("one")).status()).as("the same image again").isEqualTo(201);
        Response moved = as("adam", "PUT", tag, manifest("two"));
        assertThat(moved.status()).isEqualTo(403);
        assertThat(moved.json().path("errors").path(0).path("code").asText()).isEqualTo("DENIED");

        // With edit as well, everything of this works.
        createRole("adder-and-editor", "nx-repository-view-*-*-add", "nx-repository-view-*-*-edit");
        createUser("eve", "adder-and-editor");
        assertThat(as("eve", "PUT", "/repository/add-raw/a.txt", "2").status()).isEqualTo(201);
        assertThat(upload("eve", "add-raw", "b.txt").status()).isEqualTo(201);
        assertThat(as("eve", "PUT", "/repository/add-npm/-/package/pkg/dist-tags/beta", "\"1.0.0\"").status())
                .isEqualTo(201);
        assertThat(as("eve", "PUT", tag, manifest("two")).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("an upload through a group needs the permission on the group, replacing included")
    void uploadThroughGroup() {
        createHosted("behind-group", "raw", Map.of());
        createRepository("upload-group", "raw", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("behind-group"), "writableMember", "behind-group")));
        createRole("group-adder", "nx-repository-view-raw-upload-group-add");
        createUser("gustav", "group-adder");
        createUser("greg", "nx-viewer");

        assertThat(as("greg", "PUT", "/repository/upload-group/a.txt", "1").status()).isEqualTo(403);
        assertThat(as("gustav", "PUT", "/repository/upload-group/a.txt", "1").status()).isEqualTo(201);
        assertThat(as("gustav", "PUT", "/repository/upload-group/a.txt", "2").status()).isEqualTo(403);
        assertThat(as("gustav", "PUT", "/repository/behind-group/b.txt", "1").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("a group of Docker repositories: the permission on the group counts, for pull, push and moving a tag")
    void dockerGroup() {
        createHosted("dg-team", "docker", Map.of("writePolicy", "ALLOW"));
        createHosted("dg-base", "docker", Map.of("writePolicy", "ALLOW"));
        createRepository("dg-all", "docker", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("dg-team", "dg-base"), "writableMember", "dg-team")));
        String layer = "a layer only dg-base has";
        String digest = sha256(layer);
        assertThat(put("/repository/dg-base/v2/base/manifests/1", manifest("base"),
                "Content-Type", "application/vnd.oci.image.index.v1+json").status()).isEqualTo(201);
        assertThat(post("/repository/dg-base/v2/base/blobs/uploads/?digest=" + digest, layer).status()).isEqualTo(201);

        createRole("dg-reader", "nx-repository-view-docker-dg-all-read");
        createRole("dg-adder", "nx-repository-view-docker-dg-all-add", "nx-repository-view-docker-dg-all-read");
        createRole("dg-push-only", "nx-repository-view-docker-dg-all-add", "nx-repository-view-docker-dg-team-read");
        createRole("dg-member", "nx-repository-view-docker-dg-base-read");
        createUser("rita", "dg-reader");
        createUser("andy", "dg-adder");
        createUser("paul", "dg-push-only");
        createUser("mona", "dg-member");

        String all = "/repository/dg-all/v2/";
        for (String path : List.of("base/manifests/1", "base/blobs/" + digest, "base/tags/list", "_catalog")) {
            assertThat(as("rita", "GET", all + path, null).status()).as(path).isEqualTo(200);
            assertThat(as("paul", "GET", all + path, null).status()).as(path).isEqualTo(403);
            assertThat(as("mona", "GET", all + path, null).status()).as(path).isEqualTo(403);
        }
        assertThat(as("rita", "GET", "/repository/dg-base/v2/base/manifests/1", null).status()).isEqualTo(403);

        assertThat(as("rita", "PUT", all + "app/manifests/1", manifest("one")).status()).isEqualTo(403);
        assertThat(as("rita", "POST", all + "app/blobs/uploads/", "").status()).isEqualTo(403);
        assertThat(as("andy", "PUT", all + "app/manifests/1", manifest("one")).status()).isEqualTo(201);
        Response moved = as("andy", "PUT", all + "app/manifests/1", manifest("two"));
        assertThat(moved.status()).isEqualTo(403);
        assertThat(moved.json().path("errors").path(0).path("code").asText()).isEqualTo("DENIED");
        assertThat(as("andy", "PUT", "/repository/dg-team/v2/app/manifests/2", manifest("one")).status()).isEqualTo(403);

        // Copying the layer of another member is reading from the group.
        String image = "{\"schemaVersion\":2,\"mediaType\":\"application/vnd.oci.image.manifest.v1+json\","
                + "\"config\":{\"mediaType\":\"application/vnd.oci.image.config.v1+json\",\"digest\":\"" + digest
                + "\",\"size\":" + layer.length() + "},\"layers\":[]}";
        Response refused = as("paul", "PUT", all + "loot/manifests/1", image);
        assertThat(refused.status()).as(refused.body()).isEqualTo(400);
        assertThat(as("paul", "GET", "/repository/dg-team/v2/loot/blobs/" + digest, null).status()).isEqualTo(404);
        assertThat(as("andy", "PUT", all + "onbase/manifests/1", image).status()).isEqualTo(201);
        assertThat(get("/repository/dg-team/v2/onbase/blobs/" + digest).body()).isEqualTo(layer);
    }

    /** Status, headers and body: a name can be in each of them. */
    private String everythingSaidTo(String userId, String method, String path, byte[] body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url(path)))
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body))
                .header("Authorization", basic(userId))
                .header("Content-Type", path.contains("/manifests/")
                        ? "application/vnd.oci.image.index.v1+json" : "application/json");
        HttpResponse<String> response = http.send(request.build(), BodyHandlers.ofString());
        return response.statusCode() + " " + response.headers().map() + " " + response.body();
    }

    @Test
    @DisplayName("what goes wrong in the member of a group is told without its name, unless the caller may know it")
    void namesOfMembers() throws Exception {
        Map<String, Object> once = Map.of("writePolicy", "ALLOW_ONCE");
        for (String format : List.of("raw", "npm", "maven2", "nuget", "docker")) {
            createRepository("nm-secret-proxy-" + format, format, "PROXY",
                    Map.of("proxy", Map.of("remoteUrl", "http://127.0.0.1:1/")));
            createHosted("nm-secret-" + format, format, once);
            createRepository("nm-all-" + format, format, "GROUP", Map.of("group", Map.of(
                    "memberNames", List.of("nm-secret-proxy-" + format, "nm-secret-" + format),
                    "writableMember", "nm-secret-" + format)));
        }
        createHosted("nm-secret-releases", "maven2", Map.of("maven", Map.of("versionPolicy", "RELEASE")));
        createRepository("nm-releases", "maven2", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("nm-secret-releases"), "writableMember", "nm-secret-releases")));
        createHosted("nm-secret-closed", "docker", Map.of("writePolicy", "DENY"));
        createRepository("nm-closed", "docker", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("nm-secret-closed"), "writableMember", "nm-secret-closed")));
        String[] rights = Stream.of("browse", "read", "add", "edit")
                .flatMap(action -> Stream.of("all-raw", "all-npm", "all-maven2", "all-nuget", "all-docker", "releases", "closed")
                        .map(name -> "nx-repository-view-*-nm-" + name + "-" + action))
                .toArray(String[]::new);
        createRole("nm-groups", rights);
        createUser("nora", "nm-groups");
        createRole("nm-everything", "nx-repository-view-*-*-*");
        createUser("omar", "nm-everything");

        byte[] file = "x".getBytes(StandardCharsets.UTF_8);
        String tag = "/repository/nm-all-docker/v2/app/manifests/1";
        assertThat(as("nora", "PUT", "/repository/nm-all-raw/a.txt", "x").status()).isEqualTo(201);
        assertThat(as("nora", "PUT", "/repository/nm-all-npm/pkg", npmDocument("1.0.0")).status()).isEqualTo(201);
        assertThat(as("nora", "PUT", "/repository/nm-all-maven2/org/x/1/x-1.pom", pom("1")).status()).isEqualTo(201);
        assertThat(as("nora", "PUT", "/repository/nm-all-maven2/org/x/maven-metadata.xml", "<metadata/>").status()).isEqualTo(201);
        assertThat(as("nora", "PUT", tag, manifest("one")).status()).isEqualTo(201);
        assertThat(everythingSaidTo("nora", "PUT", "/repository/nm-all-nuget/api/v2/package", nupkg("Pkg", "1.0.0")))
                .startsWith("201");

        // What is asked, the status, and whether somebody who may know the member finds its name.
        record Case(String method, String path, byte[] body, String status, boolean names) {}
        byte[] npm = npmDocument("1.0.0").getBytes(StandardCharsets.UTF_8);
        for (Case question : List.of(
                new Case("GET", "/repository/nm-all-raw/none", null, "502", true),
                new Case("GET", "/repository/nm-all-npm/pkg", null, "200", true),
                new Case("GET", "/repository/nm-all-npm/none", null, "502", true),
                new Case("GET", "/repository/nm-all-maven2/org/x/maven-metadata.xml", null, "200", true),
                new Case("GET", "/repository/nm-all-nuget/v3/registrations/none/index.json", null, "502", true),
                new Case("GET", "/repository/nm-all-docker/v2/none/manifests/1", null, "502", true),
                new Case("GET", "/repository/nm-all-docker/v2/none/tags/list", null, "502", true),
                new Case("PUT", "/repository/nm-all-raw/a.txt", file, "400", true),
                new Case("PUT", "/repository/nm-all-npm/pkg", npm, "400", true),
                new Case("PUT", "/repository/nm-all-maven2/org/x/1/x-1.pom", file, "400", true),
                new Case("PUT", "/repository/nm-all-nuget/api/v2/package", nupkg("Pkg", "1.0.0"), "409", false),
                new Case("PUT", tag, manifest("two").getBytes(StandardCharsets.UTF_8), "400", true),
                new Case("PUT", "/repository/nm-releases/org/x/1-SNAPSHOT/x-1-SNAPSHOT.jar", file, "400", false),
                new Case("POST", "/repository/nm-closed/v2/app/blobs/uploads/", file, "400", true))) {
            String what = question.method() + " " + question.path();
            assertThat(everythingSaidTo("nora", question.method(), question.path(), question.body()))
                    .as(what).startsWith(question.status()).doesNotContain("nm-secret");
            String told = everythingSaidTo("omar", question.method(), question.path(), question.body());
            assertThat(told).as(what).startsWith(question.status());
            assertThat(told.contains("nm-secret")).as(told).isEqualTo(question.names());
        }
    }

    @Test
    @DisplayName("a push to a group of Docker repositories does not need the upstream of its proxies")
    void dockerPushWithoutUpstream() throws Exception {
        createRepository("du-proxy", "docker", "PROXY", Map.of("proxy", Map.of("remoteUrl", "http://127.0.0.1:1/")));
        createHosted("du-team", "docker", Map.of("writePolicy", "ALLOW"));
        createRepository("du-all", "docker", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("du-team", "du-proxy"), "writableMember", "du-team")));
        createRole("du-pusher", "nx-repository-view-docker-du-all-read", "nx-repository-view-docker-du-all-add");
        createRole("du-puller", "nx-repository-view-docker-du-all-read");
        createUser("dora", "du-pusher");
        createUser("dirk", "du-puller");
        String manifest = "/repository/du-all/v2/app/manifests/1";
        String layer = "/repository/du-all/v2/app/blobs/" + sha256("a layer");

        assertThat(everythingSaidTo("dora", "HEAD", layer, null)).startsWith("404");
        assertThat(everythingSaidTo("dora", "HEAD", manifest, null)).startsWith("404");
        assertThat(as("dora", "PUT", manifest, manifest("one")).status()).isEqualTo(201);
        assertThat(everythingSaidTo("dora", "HEAD", manifest, null)).startsWith("200");

        String missing = "/repository/du-all/v2/other/manifests/1";
        assertThat(everythingSaidTo("dora", "GET", missing, null)).startsWith("502");
        assertThat(everythingSaidTo("dirk", "HEAD", missing, null)).as("may not push").startsWith("502");
        assertThat(everythingSaidTo("dirk", "HEAD", layer, null)).startsWith("502");
    }

    @Test
    @DisplayName("a password that is remembered is worth nothing once the account has changed")
    void rememberedPassword() {
        createHosted("rm-files", "raw", Map.of());
        createRole("rm-role", "nx-repository-view-raw-rm-files-*");
        createUser("remy", "rm-role");
        assertThat(as("remy", "PUT", "/repository/rm-files/1", "x").status()).isEqualTo(201);

        updateUser("remy", "ACTIVE");
        assertThat(as("remy", "PUT", "/repository/rm-files/2", "x").status()).as("role withdrawn").isEqualTo(403);
        updateUser("remy", "LOCKED", "rm-role");
        assertThat(as("remy", "PUT", "/repository/rm-files/2", "x").status()).as("locked").isEqualTo(401);
        updateUser("remy", "ACTIVE", "rm-role");
        assertThat(as("remy", "PUT", "/repository/rm-files/2", "x").status()).isEqualTo(201);

        assertThat(putJson("/api/v1/security/users/remy/change-password", Map.of("password", "another-password")).status())
                .isEqualTo(204);
        assertThat(as("remy", "PUT", "/repository/rm-files/3", "x").status()).as("old password").isEqualTo(401);
        assertThat(delete("/api/v1/security/users/remy").status()).isEqualTo(204);
        assertThat(as("remy", "PUT", "/repository/rm-files/3", "x").status()).as("deleted").isEqualTo(401);
    }

    @Test
    @DisplayName("what is in the blob stores concerns administrators only, whatever somebody may do with repositories")
    void blobStoreChecks() {
        createRole("all-repositories", "nx-repository-view-*-*-*", "nx-repository-admin-*-*-*");
        createUser("roger", "all-repositories", "nx-repository-manager", "nx-publisher");
        String check = "";
        for (JsonNode task : get("/api/v1/tasks").json()) {
            if (List.of("blobstore.check", "blobstore.compact").contains(task.path("type").asText())) {
                check = "/api/v1/tasks/" + task.path("id").asText() + "/run";
                assertThat(as("roger", "POST", check, "").status()).as(check).isEqualTo(403);
            }
        }
        assertThat(check).isNotEmpty();

        assertThat(as("roger", "GET", "/api/v1/admin/blob-store-checks", null).status()).isEqualTo(403);
        assertThat(as("roger", "GET", "/api/v1/admin/empty-components", null).status()).isEqualTo(403);
        assertThat(as("roger", "DELETE", "/api/v1/admin/empty-components", null).status()).isEqualTo(403);
        assertThat(get("/api/v1/admin/blob-store-checks").json().findValuesAsText("blobStore")).contains("default");
    }

    @Test
    @DisplayName("the health check tells everybody whether it is up, and administrators only what it consists of")
    void healthDetails() {
        createRole("all-repositories", "nx-repository-view-*-*-*", "nx-repository-admin-*-*-*");
        createUser("henry", "all-repositories", "nx-viewer");

        JsonNode complete = get("/actuator/health").json();
        assertThat(complete.path("status").asText()).isEqualTo("UP");
        assertThat(complete.path("components").path("blobStore").path("details")).isNotEmpty();

        Response probe = send(null, "GET", "/actuator/health", null);
        assertThat(probe.status()).isEqualTo(200);
        assertThat(probe.json().path("status").asText()).isEqualTo("UP");
        assertThat(probe.json().has("components")).isFalse();
        assertThat(as("henry", "GET", "/actuator/health", null)).isEqualTo(probe);
        assertThat(as("henry", "GET", "/actuator/health/blobStore", null).status()).isEqualTo(404);
        assertThat(get("/actuator/health/blobStore").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("a routing rule is assigned with the permission for the settings of the repository, and with no other")
    void routingRule() {
        assertThat(postJson("/api/v1/routing-rules", Map.of(
                "name", "rp-rule", "mode", "BLOCK", "matchers", List.of("/com/acme/.*"))).status()).isEqualTo(201);
        Map<String, Object> remote = Map.of("remoteUrl", "http://127.0.0.1:1/");
        for (String name : List.of("rp-hers", "rp-other")) {
            Response created = createRepository(name, "raw", "PROXY", Map.of("proxy", remote));
            assertThat(created.status()).as(created.body()).isEqualTo(201);
        }
        createRole("rp-manager", "nx-repository-admin-raw-rp-hers-edit", "nx-repository-view-raw-*-*");
        createUser("rosa", "rp-manager");
        String assignment = JSON.valueToTree(Map.of("online", true, "attributes", Map.of("proxy", Map.of(
                "remoteUrl", "http://127.0.0.1:1/", "routingRule", "rp-rule")))).toString();

        assertThat(as("rosa", "PUT", "/api/v1/repositories/rp-other", assignment).status())
                .as("all rights to the content are none to the settings").isEqualTo(403);
        assertThat(as("rosa", "PUT", "/api/v1/repositories/rp-hers", assignment).status()).isEqualTo(200);
        assertThat(as("rosa", "GET", "/repository/rp-hers/com/acme/a", null).status()).isEqualTo(403);

        assertThat(as("rosa", "GET", "/api/v1/routing-rules", null).status()).isEqualTo(403);
        assertThat(as("rosa", "PUT", "/api/v1/routing-rules/rp-rule",
                "{\"name\":\"rp-rule\",\"mode\":\"ALLOW\",\"matchers\":[\".*\"]}").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("repository settings: format and name count, and a group is no way around a role")
    void repositorySettings() {
        createHosted("not-for-martha", "raw", Map.of());
        createHosted("own-files", "raw", Map.of());
        createRole("raw-manager", "nx-repository-admin-raw-martha-files-*", "nx-repository-admin-raw-martha-group-*",
                "nx-repository-view-raw-own-files-read");
        createUser("martha", "raw-manager");

        assertThat(createRepositoryAs("martha", "martha-files", "raw", "HOSTED", Map.of()).status()).isEqualTo(201);
        assertThat(createRepositoryAs("martha", "martha-files", "npm", "HOSTED", Map.of()).status()).isEqualTo(403);
        assertThat(createRepositoryAs("martha", "others", "raw", "HOSTED", Map.of()).status()).isEqualTo(403);

        Response group = createRepositoryAs("martha", "martha-group", "raw", "GROUP",
                Map.of("memberNames", List.of("own-files", "not-for-martha")));
        assertThat(group.status()).isEqualTo(403);
        assertThat(group.json().path("message").asText()).contains("not-for-martha");
        assertThat(createRepositoryAs("martha", "martha-group", "raw", "GROUP",
                        Map.of("memberNames", List.of("own-files", "martha-files"))).status())
                .isEqualTo(201);
        assertThat(as("martha", "PUT", "/api/v1/repositories/martha-group/members", "[\"not-for-martha\"]").status())
                .isEqualTo(403);
        assertThat(as("martha", "PUT", "/api/v1/repositories/martha-group/members", "[\"own-files\"]").status())
                .isEqualTo(200);

        Map<String, Object> passOn = Map.of("online", true, "attributes",
                Map.of("group", Map.of("memberNames", List.of("own-files"), "writableMember", "own-files")));
        assertThat(as("martha", "PUT", "/api/v1/repositories/martha-group",
                                JSON.valueToTree(passOn).toString()).status())
                .as("own-files is hers to read, not to publish to")
                .isEqualTo(403);
        assertThat(putJson("/api/v1/repositories/martha-group", passOn).status()).isEqualTo(200);
        assertThat(as("martha", "PUT", "/api/v1/repositories/martha-group/members", "[]").status()).isEqualTo(200);
        assertThat(as("martha", "GET", "/api/v1/repositories/martha-group", null).json()
                        .path("attributes").path("group").path("writableMember").asText())
                .as("changing the members leaves the other settings alone")
                .isEqualTo("own-files");
        assertThat(as("martha", "DELETE", "/api/v1/repositories/own-files", null).status()).isEqualTo(403);
        assertThat(as("martha", "DELETE", "/api/v1/repositories/martha-files", null).status()).isEqualTo(204);

        JsonNode listed = as("martha", "GET", "/api/v1/repositories", null).json();
        assertThat(listed.findValuesAsText("name")).containsExactlyInAnyOrder("own-files", "martha-group");
        for (JsonNode repository : listed) {
            boolean hers = "martha-group".equals(repository.path("name").asText());
            assertThat(repository.path("permissions").path("changeSettings").asBoolean()).isEqualTo(hers);
            assertThat(repository.path("permissions").path("deleteRepository").asBoolean()).isEqualTo(hers);
            assertThat(repository.path("permissions").path("upload").asBoolean()).isFalse();
        }
        assertThat(as("martha", "GET", "/api/v1/security/users/me/permissions", null).json()
                        .path("createRepositories").asBoolean())
                .isTrue();
    }

    @Test
    @DisplayName("a role counts for running sessions as well, and a token ends with the access of its owner")
    void tokens() {
        createHosted("token-files", "raw", Map.of());
        createRole("token-role", "nx-repository-view-raw-token-files-add");
        createUser("tina", "token-role");
        String token = login("tina");
        assertThat(withToken(token, "PUT", "/repository/token-files/1", "x")).isEqualTo(201);

        updateRole("token-role", "nx-repository-view-raw-token-files-read");
        assertThat(withToken(token, "PUT", "/repository/token-files/2", "x")).as("privilege withdrawn").isEqualTo(403);
        updateRole("token-role", "nx-repository-view-raw-token-files-add");
        assertThat(withToken(token, "PUT", "/repository/token-files/2", "x")).isEqualTo(201);

        updateUser("tina", "ACTIVE");
        assertThat(withToken(token, "PUT", "/repository/token-files/3", "x")).as("role withdrawn").isEqualTo(403);

        updateUser("tina", "LOCKED", "token-role");
        assertThat(withToken(token, "PUT", "/repository/token-files/3", "x")).as("locked").isEqualTo(401);
        assertThat(withToken(token, "POST", "/api/v1/security/auth/refresh", "")).isEqualTo(401);
        updateUser("tina", "ACTIVE", "token-role");
        assertThat(withToken(token, "PUT", "/repository/token-files/3", "x")).as("unlocked").isEqualTo(401);

        String second = login("tina");
        assertThat(as("tina", "PUT", "/api/v1/security/users/me/change-password",
                        "{\"currentPassword\":\"" + PASSWORD + "\",\"password\":\"another-password\"}").status())
                .isEqualTo(204);
        assertThat(withToken(second, "POST", "/api/v1/security/auth/refresh", "")).as("new password").isEqualTo(401);

        assertThat(delete("/api/v1/security/users/tina").status()).isEqualTo(204);
        createUser("tina", "nx-admin");
        assertThat(withToken(second, "GET", "/api/v1/security/users", null)).as("another tina").isEqualTo(401);
    }

    @Test
    @DisplayName("the preview names who would lose something, and turning the switch on does what it said")
    void switchAndPreview() throws Exception {
        createHosted("switch-files", "raw", Map.of());
        createUser("old-ci", "nx-anonymous");
        createUser("new-ci", "nx-publisher");
        assertThat(putJson("/api/v1/security/repository-permissions", Map.of("enforced", false)).status())
                .isEqualTo(200);

        for (String user : List.of("old-ci", "new-ci")) {
            assertThat(as(user, "PUT", "/repository/switch-files/" + user, "x").status()).as(user).isEqualTo(201);
        }
        assertThat(as("old-ci", "GET", "/repository/switch-files/old-ci", null).status()).isEqualTo(200);
        assertThat(as("old-ci", "DELETE", "/repository/switch-files/old-ci", null).status()).isLessThan(300);
        assertThat(as("old-ci", "GET", "/api/v1/repositories", null).body()).contains("maven-releases");
        awaitAuditLog("switch-files", 4);

        List<String> losses = new ArrayList<>();
        for (JsonNode loss : get("/api/v1/security/repository-permissions/preview").json().path("losses")) {
            if ("switch-files".equals(loss.path("repository").asText())) {
                losses.add(loss.path("userId").asText() + " " + loss.path("permission").asText());
                assertThat(loss.path("certain").asBoolean()).isTrue();
            }
        }
        assertThat(losses).containsExactly("old-ci add", "old-ci delete");

        Response on = putJson("/api/v1/security/repository-permissions", Map.of("enforced", true));
        assertThat(on.json().path("updatedBy").asText()).isEqualTo("admin");
        assertThat(as("old-ci", "PUT", "/repository/switch-files/2", "x").status()).isEqualTo(403);
        assertThat(as("new-ci", "PUT", "/repository/switch-files/2", "x").status()).isEqualTo(201);
        assertThat(as("new-ci", "PUT", "/api/v1/security/repository-permissions", "{\"enforced\":false}").status())
                .isEqualTo(403);
        assertThat(putJson("/api/v1/security/repository-permissions", Map.of()).status()).isEqualTo(400);
    }

    /** The guest borrows the role of the account {@code anonymous}, which can be another one. */
    @Test
    @DisplayName("anonymous access reads what its role allows")
    void guest() {
        createHosted("open-files", "raw", Map.of());
        createHosted("closed-files", "raw", Map.of());
        put("/repository/open-files/a", "a");
        put("/repository/closed-files/a", "a");
        createRole("open-only", "nx-repository-view-raw-open-files-*");
        var anonymous = users.findById("anonymous").orElseThrow();
        var before = Set.copyOf(anonymous.getRoles());
        anonymous.setRoles(Set.of("open-only"));
        users.save(anonymous);
        try {
            assertThat(send(null, "GET", "/repository/open-files/a", null).status()).isEqualTo(200);
            assertThat(send(null, "GET", "/repository/closed-files/a", null).status()).isEqualTo(401);
            assertThat(send(null, "PUT", "/repository/open-files/b", "b").status()).isEqualTo(401);
            assertThat(send(null, "DELETE", "/repository/open-files/a", null).status()).isEqualTo(401);
        } finally {
            anonymous.setRoles(before);
            users.save(anonymous);
        }
    }

    /** The parameter must not be readable for the controller where the chain has not seen it. */
    @Test
    @DisplayName("an upload cannot hide which repository it is for")
    void hiddenUploadTarget() {
        createHosted("upload-open", "raw", Map.of());
        createHosted("upload-closed", "raw", Map.of());
        createRole("uploader", "nx-repository-view-raw-upload-open-add");
        createUser("ursula", "uploader");
        String file = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"x\"\r\n\r\nx\r\n";
        String asField = "--b\r\nContent-Disposition: form-data; name=\"repository\"\r\n\r\nupload-closed\r\n";
        String asFile = "--b\r\nContent-Disposition: form-data; name=\"repository\"; filename=\"r\"\r\n\r\nupload-closed\r\n";

        for (String query : List.of("", "?repository=upload-open", "?repository=upload-closed")) {
            for (String target : List.of(asField, asFile)) {
                Response response = send(basic("ursula"), "POST", "/api/v1/components/upload" + query,
                        target + file + "--b--\r\n", "Content-Type", "multipart/form-data; boundary=b");
                assertThat(response.status() >= 400 || query.endsWith("open")).as(query + target).isTrue();
            }
        }
        assertThat(get("/api/v1/components?repository=upload-closed").json().path("items")).isEmpty();
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private void createUser(String userId, String... roles) {
        delete("/api/v1/security/users/" + userId);
        Response response = postJson("/api/v1/security/users", user(userId, "ACTIVE", roles));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
    }

    private void updateUser(String userId, String status, String... roles) {
        Response response = putJson("/api/v1/security/users/" + userId, user(userId, status, roles));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
    }

    private static Map<String, Object> user(String userId, String status, String... roles) {
        return Map.of("userId", userId, "firstName", "First", "lastName", "Last",
                "emailAddress", userId + "@example.com", "password", PASSWORD, "status", status,
                "roles", List.of(roles));
    }

    private void createRole(String id, String... privileges) {
        delete("/api/v1/security/roles/" + id);
        Response response = postJson("/api/v1/security/roles", role(id, privileges));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
    }

    private void updateRole(String id, String... privileges) {
        assertThat(putJson("/api/v1/security/roles/" + id, role(id, privileges)).status()).isEqualTo(200);
    }

    private static Map<String, Object> role(String id, String... privileges) {
        return Map.of("id", id, "name", id, "description", "", "privileges", List.of(privileges), "roles", List.of());
    }

    private Response createRepositoryAs(
            String userId, String name, String format, String type, Map<String, Object> attributes) {
        try {
            return send(basic(userId), "POST", "/api/v1/repositories", JSON.writeValueAsString(Map.of(
                    "name", name, "format", format, "type", type, "online", true,
                    "blobStoreName", "default", "attributes", attributes)), "Content-Type", "application/json");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private Response upload(String userId, String repository, String filename) {
        String body = "--b\r\nContent-Disposition: form-data; name=\"repository\"\r\n\r\n" + repository + "\r\n"
                + "--b\r\nContent-Disposition: form-data; name=\"directory\"\r\n\r\nforms\r\n"
                + "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n\r\nx\r\n"
                + "--b--\r\n";
        return send(basic(userId), "POST", "/api/v1/components/upload", body,
                "Content-Type", "multipart/form-data; boundary=b");
    }

    private String componentId(String repository) {
        return get("/api/v1/components?repository=" + repository).json().path("items").path(0).path("id").asText();
    }

    private String login(String userId) {
        Response response = send(null, "POST", "/api/v1/security/auth/login",
                "{\"username\":\"" + userId + "\",\"password\":\"" + PASSWORD + "\"}",
                "Content-Type", "application/json");
        assertThat(response.status()).isEqualTo(200);
        return response.json().path("token").asText();
    }

    private int withToken(String token, String method, String path, String body) {
        return send("Bearer " + token, method, path, body).status();
    }

    private Response as(String userId, String method, String path, String body) {
        return send(basic(userId), method, path, body,
                "Content-Type", path.contains("/manifests/")
                        ? "application/vnd.oci.image.manifest.v1+json" : "application/json");
    }

    private static String basic(String userId) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((userId + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
    }

    private Response send(String authorization, String method, String path, String body, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url(path)))
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), BodyHandlers.ofString());
            return new Response(
                    response.statusCode(), response.headers().firstValue("Content-Type").orElse(null), response.body());
        } catch (IOException e) {
            throw new IllegalStateException(method + " " + path, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The audit log is written a moment after the request. */
    private void awaitAuditLog(String repository, int entries) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Integer found = jdbc.queryForObject(
                    "SELECT count(*) FROM audit_log WHERE repository = ?", Integer.class, repository);
            if (found != null && found >= entries) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("the audit log has no " + entries + " entries for " + repository);
    }

    private static String pom(String version) {
        return "<project><modelVersion>4.0.0</modelVersion><groupId>org.example</groupId>"
                + "<artifactId>lib</artifactId><version>" + version + "</version></project>";
    }

    private static String manifest(String marker) {
        return "{\"schemaVersion\":2,\"mediaType\":\"application/vnd.oci.image.index.v1+json\",\"manifests\":[],"
                + "\"annotations\":{\"marker\":\"" + marker + "\"}}";
    }

    private static String sha256(String content) {
        try {
            return "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String npmDocument(String version) {
        try {
            Map<String, Object> manifest = Map.of("name", "pkg", "version", version);
            String tarball = Base64.getEncoder().encodeToString(tarball(manifest));
            return JSON.writeValueAsString(Map.of(
                    "name", "pkg",
                    "dist-tags", Map.of("latest", version),
                    "versions", Map.of(version, manifest),
                    "_attachments", Map.of("pkg-" + version + ".tgz", Map.of("data", tarball))));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
