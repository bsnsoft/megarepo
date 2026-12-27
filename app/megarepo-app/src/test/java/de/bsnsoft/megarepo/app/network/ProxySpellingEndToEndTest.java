package de.bsnsoft.megarepo.app.network;

import com.sun.net.httpserver.HttpServer;
import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import de.bsnsoft.megarepo.database.entity.AdvisoryAffectedEntity;
import de.bsnsoft.megarepo.database.entity.AdvisoryEntity;
import de.bsnsoft.megarepo.database.repository.AdvisoryAffectedJpaRepository;
import de.bsnsoft.megarepo.database.repository.AdvisoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An upstream decodes the path of a request, and answers {@code ev%69l} with {@code evil}. A
 * package that is blocked must not be delivered because somebody asks for it like that.
 */
class ProxySpellingEndToEndTest extends HostedRepositoryTestBase {

    private static HttpServer upstream;

    @Autowired private RepositoryJpaRepository repositories;
    @Autowired private AdvisoryJpaRepository advisories;
    @Autowired private AdvisoryAffectedJpaRepository affected;

    @BeforeAll
    static void startUpstream() throws Exception {
        upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        upstream.createContext("/", exchange -> {
            byte[] body = exchange.getRequestURI().getPath().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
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

    @Test
    @DisplayName("the firewall knows a blocked package in every spelling, in every format")
    void firewall() {
        assertBlocked("maven2", "maven", "com.evil", "lib", List.of(
                "com/evil/lib/1.0/lib-1.0.jar", "com/ev%69l/lib/1.0/lib-1.0.jar", "com/evil/lib/1.0/l%69b-1.0.jar"),
                "com/good/lib/1.0/lib-1.0.jar");
        assertBlocked("npm", "npm", null, "evil", List.of(
                "evil/-/evil-1.0.0.tgz", "ev%69l/-/evil-1.0.0.tgz", "evil/-/ev%69l-1.0.0.tgz"),
                "good/-/good-1.0.0.tgz");
        assertBlocked("npm", "npm", "@evil", "lib", List.of(
                "@evil/lib/-/lib-1.0.0.tgz", "%40evil/lib/-/lib-1.0.0.tgz", "@ev%69l%2flib/-/lib-1.0.0.tgz"),
                "@good/lib/-/lib-1.0.0.tgz");
        assertBlocked("pypi", "pypi", null, "evil", List.of(
                "packages/evil-1.0.tar.gz", "packages/ev%69l-1.0.tar.gz"),
                "packages/good-1.0.tar.gz");
    }

    @Test
    @DisplayName("and so does the blacklist of a proxy")
    void blacklist() {
        createProxy("spelling-blacklist", "maven2", Map.of("blacklist", List.of("com/evil/.*")));

        for (String path : List.of("com/evil/lib/1.0/lib-1.0.jar", "com/ev%69l/lib/1.0/lib-1.0.jar")) {
            assertThat(get("/repository/spelling-blacklist/" + path).status()).as(path).isEqualTo(403);
        }
        assertThat(get("/repository/spelling-blacklist/com/good/lib/1.0/lib-1.0.jar").status()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ helpers

    private void assertBlocked(
            String format, String purlType, String namespace, String name, List<String> spellings, String other) {
        String repository = "spelling-" + format + (namespace == null ? "" : "-scoped");
        advisory(purlType, namespace, name);
        createProxy(repository, format, Map.of());
        String id = repositories.findByName(repository).orElseThrow().getId().toString();
        assertThat(putJson("/api/v1/admin/firewall/repositories/" + id,
                Map.of("mode", "QUARANTINE", "confirmation", "QUARANTINE " + repository)).status()).isEqualTo(200);
        enforcement(true);
        try {
            for (String path : spellings) {
                assertThat(get("/repository/" + repository + "/" + path).status()).as(path).isEqualTo(403);
            }
            assertThat(get("/repository/" + repository + "/" + other).status()).as(other).isEqualTo(200);
        } finally {
            enforcement(false);
        }
    }

    private void createProxy(String name, String format, Map<String, Object> more) {
        var proxy = new HashMap<String, Object>(more);
        proxy.put("remoteUrl", "http://127.0.0.1:" + upstream.getAddress().getPort());
        Response created = createRepository(name, format, "PROXY", Map.of("proxy", proxy));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
    }

    private void enforcement(boolean enabled) {
        assertThat(putJson("/api/v1/admin/firewall/enforcement",
                Map.of("enabled", enabled, "confirmation", "ENABLE ENFORCEMENT")).status()).isEqualTo(200);
    }

    private void advisory(String type, String namespace, String name) {
        var advisory = new AdvisoryEntity();
        advisory.setId("GHSA-spelling-" + type + "-" + (namespace == null ? "" : namespace.replaceAll("\\W", "") + "-") + name);
        advisory.setSource("GHSA");
        advisory.setSummary("test");
        advisory.setSeverity("CRITICAL");
        advisory.setCvssScore(10.0);
        advisory.setPublished(Instant.now());
        advisory.setModified(Instant.now());
        advisory.setCreatedAt(Instant.now());
        advisory.setUpdatedAt(Instant.now());
        advisories.saveAndFlush(advisory);

        var range = new AdvisoryAffectedEntity();
        range.setAdvisoryId(advisory.getId());
        range.setPurlType(type);
        range.setPurlNamespace(namespace);
        range.setPurlName(name);
        range.setVersionRange(">=0, <9");
        range.setIntroduced("0");
        range.setFixed("9");
        affected.saveAndFlush(range);
    }
}
