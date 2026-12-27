package de.bsnsoft.megarepo.app.network;

import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The whole application behind a reverse proxy, which here is the test: it runs on the same
 * machine and says in {@code X-Forwarded-For} whom it speaks for.
 */
@TestPropertySource(properties = {
    "spring.servlet.multipart.max-file-size=10KB",
    "spring.servlet.multipart.max-request-size=20KB"
})
class CompanyNetworkEndToEndTest extends HostedRepositoryTestBase {

    private static final String RIGHT = "the-right-password";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Autowired
    private JdbcTemplate jdbc;

    private void createUser(String name) {
        Response created = postJson("/api/v1/security/users", Map.of(
                "userId", name, "firstName", "C", "lastName", "I", "emailAddress", name + "@example.com",
                "password", RIGHT, "status", "ACTIVE", "roles", List.of("nx-admin")));
        assertThat(created.status()).as(created.body()).isBetween(200, 201);
    }

    /** Ways to send a password. */
    private enum Way {
        BASIC, TOKEN, LOGIN;

        private HttpRequest.Builder request(CompanyNetworkEndToEndTest app, String user, String password) {
            String basic = "Basic " + Base64.getEncoder()
                    .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
            return switch (this) {
                case BASIC -> HttpRequest.newBuilder(URI.create(app.url("/api/v1/repositories")))
                        .header("Authorization", basic);
                case TOKEN -> HttpRequest.newBuilder(URI.create(app.url("/repository/docker-hosted/v2/token")))
                        .header("Authorization", basic);
                case LOGIN -> HttpRequest.newBuilder(URI.create(app.url("/api/v1/security/auth/login")))
                        .header("Content-Type", "application/json")
                        .POST(BodyPublishers.ofString(
                                "{\"username\": \"%s\", \"password\": \"%s\"}".formatted(user, password)));
            };
        }
    }

    private HttpResponse<String> login(Way way, String forwardedFor, String user, String password) throws Exception {
        return HTTP.send(way.request(this, user, password)
                .header("X-Forwarded-For", forwardedFor).header("X-Forwarded-Proto", "https").build(), BodyHandlers.ofString());
    }

    @Test
    @DisplayName("wrong passwords count on every way they can be sent, and for the address that sent them")
    void oneLimitForAllWays() throws Exception {
        createUser("guessed");
        for (int i = 0; i < 10; i++) {
            // What stands in front of the address the proxy has added is up to the client.
            assertThat(login(Way.values()[i % 3], "10.9.9." + i + ", 192.0.2.50", "guessed", "guess " + i).statusCode())
                    .isEqualTo(401);
        }

        for (Way way : Way.values()) {
            HttpResponse<String> refused = login(way, "192.0.2.50", "guessed", RIGHT);
            assertThat(refused.statusCode()).as(way.name()).isEqualTo(429);
            assertThat(refused.headers().firstValueAsLong("Retry-After").orElse(0)).as(way.name()).isBetween(800L, 900L);
            assertThat(login(way, "192.0.2.51", "guessed", RIGHT).statusCode()).as(way.name()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("200 right logins at once, next to somebody who guesses the same account from the same address")
    void builds() throws Exception {
        createUser("build-server");
        assertThat(login(Way.BASIC, "192.0.2.60", "build-server", RIGHT).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT address FROM known_logins WHERE user_id = 'build-server'", String.class))
                .containsExactly("192.0.2.60");

        var refused = new AtomicInteger();
        try (var threads = Executors.newFixedThreadPool(50)) {
            for (int i = 0; i < 200; i++) {
                int number = i;
                threads.submit(() -> {
                    if (login(Way.values()[number % 3], "192.0.2.60", "build-server", RIGHT).statusCode() != 200) {
                        refused.incrementAndGet();
                    }
                    return null;
                });
                if (i % 8 == 0) {
                    threads.submit(() -> login(Way.BASIC, "192.0.2.60", "build-server", "guess " + number));
                }
            }
        }
        assertThat(refused).hasValue(0);
    }

    @Test
    @DisplayName("an artifact is recorded with the address of the client, not with what the client claims")
    void recordedAddress() throws Exception {
        createHosted("company-raw", "raw", Map.of());
        assertThat(put("/repository/company-raw/a.txt", "a", "X-Forwarded-For", "1.2.3.4, 192.0.2.70").status())
                .isBetween(200, 201);

        assertThat(jdbc.queryForObject(
                "SELECT a.created_by_ip FROM assets a JOIN repositories r ON r.id = a.repository_id "
                        + "WHERE r.name = 'company-raw'", String.class))
                .isEqualTo("192.0.2.70");
    }

    @Test
    @DisplayName("an upload that is too large is answered with 413, a smaller one is stored")
    void uploadLimit() {
        createHosted("company-upload", "raw", Map.of());
        String path = "/api/v1/components/upload?repository=company-upload";

        assertThat(postForm(path, "small.bin", Map.of("raw.directory", "/", "raw.asset1", new byte[1024],
                "raw.asset1.filename", "small.bin")).status()).isLessThan(300);
        assertThat(postForm(path, "large.bin", Map.of("raw.directory", "/", "raw.asset1", new byte[15 * 1024],
                "raw.asset1.filename", "large.bin")).status()).isEqualTo(413);
    }

    @Test
    @DisplayName("an image that is pushed to a group is pulled from it, with a login for the group only")
    void dockerGroup() throws Exception {
        createHosted("company-docker", "docker", Map.of());
        Response group = createRepository("company-docker-all", "docker", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("company-docker"), "writableMember", "company-docker")));
        assertThat(group.status()).as(group.body()).isEqualTo(201);

        HttpResponse<String> challenge = HTTP.send(HttpRequest.newBuilder(URI.create(url("/repository/company-docker-all/v2/")))
                .header("X-Forwarded-Proto", "https").header("X-Forwarded-Host", "docker.example").build(), BodyHandlers.ofString());
        assertThat(challenge.statusCode()).isEqualTo(401);
        assertThat(challenge.headers().firstValue("WWW-Authenticate").orElse(""))
                .contains("https://docker.example/repository/company-docker-all/v2/token");

        byte[] config = "{}".getBytes(StandardCharsets.UTF_8);
        String base = "/repository/company-docker-all/v2/team/app/";
        assertThat(post(base + "blobs/uploads/?digest=" + digest(config), "{}",
                "Content-Type", "application/octet-stream").status()).isEqualTo(201);
        String manifest = ("{\"schemaVersion\":2,\"mediaType\":\"application/vnd.oci.image.manifest.v1+json\","
                + "\"config\":{\"mediaType\":\"application/vnd.oci.image.config.v1+json\",\"digest\":\"%s\",\"size\":2},"
                + "\"layers\":[]}").formatted(digest(config));
        assertThat(put(base + "manifests/1.0", manifest, "Content-Type", "application/vnd.oci.image.manifest.v1+json")
                .status()).isEqualTo(201);

        assertThat(get(base + "manifests/1.0").body()).isEqualTo(manifest);
        assertThat(get(base + "blobs/" + digest(config)).body()).isEqualTo("{}");
        assertThat(get(base + "tags/list").json().path("tags").path(0).asText()).isEqualTo("1.0");
        assertThat(get("/repository/company-docker/v2/team/app/manifests/1.0").status()).isEqualTo(200);
        assertThat(get(base + "manifests/2.0").status()).isEqualTo(404);
    }

    private static String digest(byte[] content) throws Exception {
        return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
