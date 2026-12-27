package de.bsnsoft.megarepo.app.network;

import com.sun.net.httpserver.HttpServer;
import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/** What a routing rule keeps back does not reach the upstream, which writes down every request. */
class RoutingRulesEndToEndTest extends HostedRepositoryTestBase {

    private static final List<String> ASKED = new CopyOnWriteArrayList<>();
    private static HttpServer upstream;

    @BeforeAll
    static void startUpstream() throws Exception {
        upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        upstream.createContext("/", exchange -> {
            ASKED.add(exchange.getRequestURI().getRawPath());
            byte[] body = ("public " + exchange.getRequestURI().getPath()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
    }

    @AfterAll
    static void stopUpstream() {
        upstream.stop(0);
    }

    @BeforeEach
    void forget() {
        ASKED.clear();
    }

    private void createRule(String name, String mode, String... patterns) {
        Response created = postJson("/api/v1/routing-rules", Map.of(
                "name", name, "mode", mode, "matchers", List.of(patterns)));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
    }

    private static Map<String, Object> proxy(String rule) {
        var proxy = new HashMap<String, Object>(Map.of(
                "remoteUrl", "http://127.0.0.1:" + upstream.getAddress().getPort()));
        if (rule != null) {
            proxy.put("routingRule", rule);
        }
        return Map.of("proxy", proxy);
    }

    private void createProxy(String name, String format, String rule) {
        Response created = createRepository(name, format, "PROXY", proxy(rule));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
    }

    @Test
    @DisplayName("a stored rule changes nothing until a repository uses it")
    void withoutAssignment() {
        createRule("rr-unused", "BLOCK", ".*");
        createProxy("rr-free", "raw", null);

        assertThat(get("/repository/rr-free/com/acme/a").status()).isEqualTo(200);
        assertThat(get("/api/v1/routing-rules/rr-unused").json().path("repositories")).isEmpty();
    }

    @Test
    @DisplayName("a blocked path is refused, does not go out, and is not served from the cache either")
    void block() {
        createRule("rr-block", "BLOCK", "/com/acme/.*");
        createProxy("rr-blocked", "raw", null);
        assertThat(get("/repository/rr-blocked/com/acme/cached").status()).isEqualTo(200);
        assertThat(putJson("/api/v1/repositories/rr-blocked", Map.of("online", true, "attributes", proxy("rr-block")))
                .status()).isEqualTo(200);
        ASKED.clear();

        Response refused = get("/repository/rr-blocked/com/acme/new");
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.body()).contains("rr-block");
        assertThat(get("/repository/rr-blocked/com/%61cme/new").status()).isEqualTo(403);
        assertThat(get("/repository/rr-blocked/com/acme/cached").status()).isEqualTo(403);
        assertThat(ASKED).isEmpty();

        assertThat(get("/repository/rr-blocked/org/other").status()).isEqualTo(200);
        assertThat(ASKED).containsExactly("/org/other");
    }

    @Test
    @DisplayName("in a group the next member is asked, and nobody has it if there is none")
    void group() {
        createRule("rr-allow", "ALLOW", "/org/.*");
        createProxy("rr-public", "raw", "rr-allow");
        createHosted("rr-ours", "raw", Map.of());
        assertThat(put("/repository/rr-ours/com/acme/a", "ours").status()).isLessThan(300);
        assertThat(createRepository("rr-all", "raw", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("rr-public", "rr-ours")))).status()).isEqualTo(201);

        assertThat(get("/repository/rr-all/com/acme/a").body()).isEqualTo("ours");
        assertThat(get("/repository/rr-all/com/acme/b").status()).isEqualTo(404);
        assertThat(ASKED).isEmpty();
        assertThat(get("/repository/rr-all/org/other").body()).isEqualTo("public /org/other");
    }

    @Test
    @DisplayName("every format is judged by its own spelling of the path")
    void formats() {
        createRule("rr-names", "BLOCK",
                "/simple/acme-lib/.*", "/v3-flatcontainer/acme[.]lib/.*", "/@acme/.*", "/v2/acme/.*", "/com/acme/.*");
        for (String format : List.of("pypi", "nuget", "npm", "docker", "maven2")) {
            createProxy("rr-" + format, format, "rr-names");
        }
        var allowed = new ArrayList<String>();
        for (String path : List.of(
                "rr-pypi/simple/acme-lib/", "rr-pypi/simple/Acme_Lib", "rr-pypi/simple/acme.%6cib/",
                "rr-nuget/v3-flatcontainer/Acme.Lib/index.json", "rr-nuget/v3-flatcontainer/%41cme.Lib/index.json",
                "rr-nuget/v3-flatcontainer/ACME.LIB/1.0/acme.lib.1.0.nupkg",
                "rr-npm/@acme/lib", "rr-npm/@acme%2flib", "rr-npm/@acme/lib/-/lib-1.0.0.tgz",
                "rr-docker/v2/acme/app/manifests/1.0", "rr-docker/v2/acme/app/tags/list",
                "rr-maven2/com/acme/app/maven-metadata.xml")) {
            if (get("/repository/" + path).status() != 403) {
                allowed.add(path);
            }
        }
        assertThat(allowed).isEmpty();
        assertThat(ASKED).isEmpty();
        assertThat(get("/repository/rr-docker/v2/acme/app/manifests/1.0").json().path("errors").path(0).path("code").asText())
                .isEqualTo("DENIED");

        // The login of Docker and the entry point of NuGet are answered here.
        createRule("rr-nothing", "BLOCK", ".*");
        createProxy("rr-docker-closed", "docker", "rr-nothing");
        createProxy("rr-nuget-closed", "nuget", "rr-nothing");
        assertThat(get("/repository/rr-docker-closed/v2/").status()).isEqualTo(200);
        assertThat(get("/repository/rr-nuget-closed/index.json").status()).isEqualTo(200);
        assertThat(ASKED).isEmpty();
    }

    @Test
    @DisplayName("a rule about one version of a NuGet package applies to every spelling of it, and to no other version")
    void nugetVersion() {
        createRule("rr-version", "BLOCK", "/v3-flatcontainer/some[.]lib/1[.]0[.]0-beta/.*");
        createProxy("rr-nuget-version", "nuget", "rr-version");
        createRepository("rr-nuget-group", "nuget", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("rr-nuget-version"))));

        for (String version : List.of("1.0.0-beta", "1.0.0-Beta", "1.0-beta", "1.0.0.0-BETA", "1.0.0-beta+7", "1.0.0-beta%2B7")) {
            String path = "/v3-flatcontainer/Some.Lib/" + version + "/Some.Lib." + version + ".nupkg";
            assertThat(get("/repository/rr-nuget-version" + path).status()).as(path).isEqualTo(403);
            assertThat(get("/repository/rr-nuget-group" + path).status()).as(path).isEqualTo(404);
        }
        assertThat(ASKED).isEmpty();
        assertThat(get("/repository/rr-nuget-version/v3-flatcontainer/some.lib/1.0/some.lib.1.0.nupkg").status())
                .as("the upstream is asked, and is no NuGet server").isEqualTo(502);
        assertThat(ASKED).isNotEmpty();
    }

    @Test
    @DisplayName("a rule is stored if it can work, assigned if it exists, and deleted if nobody uses it")
    void administration() {
        assertThat(postJson("/api/v1/routing-rules", Map.of(
                "name", "rr-bad", "mode", "BLOCK", "matchers", List.of("/(.*a){12}b"))).status()).isEqualTo(400);
        assertThat(createRepository("rr-bad", "raw", "PROXY", proxy("rr-bad")).status()).isEqualTo(400);

        createRule("rr-used", "BLOCK", "/com/.*");
        createProxy("rr-user", "raw", "rr-used");
        assertThat(get("/api/v1/routing-rules/rr-used").json().path("repositories").path(0).asText()).isEqualTo("rr-user");
        Response refused = delete("/api/v1/routing-rules/rr-used");
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("rr-user");

        // A client that does not know the setting leaves it alone.
        assertThat(putJson("/api/v1/repositories/rr-user", Map.of("online", true, "attributes", proxy(null))).status())
                .isEqualTo(200);
        assertThat(get("/repository/rr-user/com/acme").status()).isEqualTo(403);
        // Changing the rule applies at once.
        assertThat(putJson("/api/v1/routing-rules/rr-used", Map.of(
                "name", "rr-used", "mode", "BLOCK", "matchers", List.of("/org/.*"))).status()).isEqualTo(200);
        assertThat(get("/repository/rr-user/com/acme").status()).isEqualTo(200);

        assertThat(putJson("/api/v1/repositories/rr-user", Map.of("online", true, "attributes", proxy(""))).status())
                .isEqualTo(200);
        assertThat(delete("/api/v1/routing-rules/rr-used").status()).isEqualTo(204);
    }
}
