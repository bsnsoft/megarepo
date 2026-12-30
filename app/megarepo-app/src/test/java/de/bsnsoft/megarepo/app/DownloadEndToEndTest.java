package de.bsnsoft.megarepo.app;

import com.sun.net.httpserver.HttpServer;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a download leaves behind — a date, an audit entry, a number in the monitoring — and
 * what it must not touch, in the real application.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DownloadEndToEndTest {

    private static final String DB_USER = "megarepo";
    private static final String DB_PASSWORD = "megarepo";
    private static final String ADMIN_PASSWORD = "a-password-of-my-own";

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("megarepo")
                    .withUsername(DB_USER)
                    .withPassword(DB_PASSWORD)
                    .withUrlParam("stringtype", "unspecified")
                    .waitingFor(Wait.forListeningPort());

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    private static Path dataDirectory;

    private static ConfigurableApplicationContext app;
    private static HttpServer upstream;

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        awaitJdbcReady();
        app = SpringApplication.run(new Class<?>[] {MegaRepoApplication.class, LocalUpstreams.class}, new String[] {
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + DB_USER,
                "--spring.datasource.password=" + DB_PASSWORD,
                "--megarepo.security.default-admin-password=" + ADMIN_PASSWORD,
                "--megarepo.data-directory=" + dataDirectory
        });

        upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        upstream.createContext("/", exchange -> {
            var body = "from upstream".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
        execute("""
                INSERT INTO repositories (name, format, type, blob_store_name, attributes)
                VALUES ('raw-proxy', 'raw', 'PROXY', 'raw-hosted', '{"proxy": {"remoteUrl": "http://127.0.0.1:%d"}}')
                """.formatted(upstream.getAddress().getPort()));
    }

    @AfterAll
    static void stop() {
        upstream.stop(0);
        app.close();
    }

    /**
     * A download used to save the whole asset as it had read it. The trigger notices that
     * even if the values happen to be the same: it fires when the statement names the column.
     */
    @ParameterizedTest
    @Order(1)
    @CsvSource({
        "maven-releases, com/example/a/1.0/a-1.0.jar",
        "npm-hosted,     a/-/a-1.0.0.tgz",
        "pypi-hosted,    packages/a-1.0.tar.gz",
        "nuget-hosted,   v3-flatcontainer/a/1.0.0/a.1.0.0.nupkg",
        "raw-hosted,     a.bin",
        "docker-hosted,  v2/a/manifests/latest",
    })
    @DisplayName("a download writes nothing to the asset but the date, in every format")
    void writesOnlyTheDate(String repository, String path) throws Exception {
        var blobs = app.getBean(BlobStoreManager.class);
        var blob = blobs.get(repository).store(new ByteArrayInputStream("content".getBytes()), Map.of());
        execute("""
                INSERT INTO assets (repository_id, format, path, blob_ref, content_type, size)
                SELECT id, format, '%s', '%s', 'application/octet-stream', 7 FROM repositories WHERE name = '%s'
                """.formatted(path, blob.toExternalForm(), repository));
        execute("""
                CREATE OR REPLACE FUNCTION refuse() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION 'a download must not write blob_ref'; END $$""");
        execute("CREATE TRIGGER no_blob_ref BEFORE UPDATE OF blob_ref ON assets "
                + "FOR EACH ROW EXECUTE FUNCTION refuse()");
        try {
            var response = send("GET", repository + "/" + path, null);

            assertThat(response.body()).isEqualTo("content");
            assertThat(response.statusCode()).isEqualTo(200);
            awaitValue("SELECT last_downloaded > now() - INTERVAL '1 minute' FROM assets WHERE path = '" + path + "'", "t");
        } finally {
            execute("DROP TRIGGER no_blob_ref ON assets");
        }
    }

    @Test
    @Order(2)
    @DisplayName("an upload is not undone by downloads of the same file at the same time")
    void uploadsSurviveDownloads() throws Exception {
        var path = "maven-snapshots/com/example/a/1.0-SNAPSHOT/maven-metadata.xml";
        // Without a file of the version there is nothing the metadata could be about.
        assertThat(send("PUT", "maven-snapshots/com/example/a/1.0-SNAPSHOT/a-1.0-SNAPSHOT.jar", "x").statusCode())
                .isEqualTo(201);
        assertThat(send("PUT", path, "round 0").statusCode()).isEqualTo(201);
        int downloads = 4;
        var together = new CyclicBarrier(downloads + 1);
        try (var threads = Executors.newFixedThreadPool(downloads)) {
            for (int round = 1; round <= 40; round++) {
                // Otherwise only the first download would write anything at all.
                execute("UPDATE assets SET last_downloaded = NULL WHERE path LIKE '%maven-metadata.xml'");
                List<Future<Integer>> running = new ArrayList<>();
                for (int i = 0; i < downloads; i++) {
                    running.add(threads.submit(() -> {
                        together.await();
                        return send("GET", path, null).statusCode();
                    }));
                }
                together.await();
                send("PUT", path, "round " + round);
                for (var download : running) {
                    assertThat(download.get()).isEqualTo(200);
                }

                assertThat(send("GET", path, null).body()).isEqualTo("round " + round);
            }
        }
    }

    @Test
    @Order(3)
    @DisplayName("the counters of docs/monitoring.md count")
    void counters() throws Exception {
        double downloads = metric("megarepo_artifacts_downloads_total");
        double uploads = metric("megarepo_artifacts_uploads_total");
        double hits = metric("megarepo_proxy_cache_hits_total");
        double misses = metric("megarepo_proxy_cache_misses_total");

        send("PUT", "raw-hosted/counted.txt", "x");
        send("GET", "raw-hosted/counted.txt", null);
        send("HEAD", "raw-hosted/counted.txt", null);
        send("GET", "raw-hosted/missing.txt", null);
        assertThat(send("GET", "raw-proxy/file.txt", null).body()).isEqualTo("from upstream");
        send("GET", "raw-proxy/file.txt", null);
        send("GET", "raw-proxy/file.txt", null);
        // Docker: announcing an upload is not an upload yet.
        send("POST", "docker-hosted/v2/image/blobs/uploads/", "");

        assertThat(metric("megarepo_artifacts_uploads_total") - uploads).isEqualTo(1);
        assertThat(metric("megarepo_artifacts_downloads_total") - downloads).isEqualTo(4);
        assertThat(metric("megarepo_proxy_cache_misses_total") - misses).isEqualTo(1);
        assertThat(metric("megarepo_proxy_cache_hits_total") - hits).isEqualTo(2);
    }

    /**
     * The date stays: Gradle and Docker only ask whether the copy they have is still the current one,
     * and a cleanup policy must not take a file that is in daily use for forgotten.
     */
    @Test
    @Order(4)
    @DisplayName("a HEAD request is no download, but shows that a file is in use")
    void headIsNoDownload() throws Exception {
        send("PUT", "raw-hosted/checked.txt", "content");
        send("HEAD", "raw-hosted/checked.txt", null);

        awaitValue("SELECT string_agg(action || ' ' || coalesce(size, 0), ', ' ORDER BY id) FROM audit_log "
                + "WHERE path = 'checked.txt'", "UPLOAD 7, HEAD 0");
        awaitValue("SELECT last_downloaded IS NOT NULL FROM assets WHERE path = 'checked.txt'", "t");
        assertThat(request("GET", "/api/v1/metrics/throughput", null).body())
                .contains("\"bytesDownloaded\"").doesNotContain("cacheHitRatio");
    }

    @Test
    @Order(5)
    @DisplayName("every download is in the audit log once the application has shut down")
    void auditIsComplete() throws Exception {
        send("PUT", "raw-hosted/audited.txt", "x");
        try (var threads = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 400; i++) {
                threads.submit(() -> send("GET", "raw-hosted/audited.txt", null));
            }
        }

        app.close();

        assertThat(query("SELECT count(*) FROM audit_log WHERE action = 'DOWNLOAD' AND path = 'audited.txt'"))
                .isEqualTo("400");
    }

    // ── Application ─────────────────────────────────────────────────────

    private static HttpResponse<String> send(String method, String path, String body) throws Exception {
        return request(method, "/repository/" + path, body);
    }

    private static HttpResponse<String> request(String method, String path, String body) throws Exception {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        String credentials = Base64.getEncoder()
                .encodeToString(("admin:" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));
        return HTTP.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Authorization", "Basic " + credentials)
                        .method(method, body == null
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static double metric(String name) throws Exception {
        return request("GET", "/actuator/prometheus", null).body().lines()
                .filter(line -> line.startsWith(name + "{"))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' '))))
                .sum();
    }

    // ── Database ────────────────────────────────────────────────────────

    private static void awaitValue(String sql, String expected) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!expected.equals(query(sql)) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(query(sql)).isEqualTo(expected);
    }

    private static String query(String sql) throws SQLException {
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), DB_USER, DB_PASSWORD);
                var statement = connection.createStatement();
                var result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getString(1);
        }
    }

    private static void execute(String sql) throws SQLException {
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), DB_USER, DB_PASSWORD);
                var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** The port forward of a VM-based Docker can lag behind the container's readiness. */
    private static void awaitJdbcReady() throws InterruptedException {
        SQLException last = null;
        for (int attempt = 0; attempt < 480; attempt++) {
            try {
                execute("SELECT 1");
                return;
            } catch (SQLException e) {
                last = e;
                Thread.sleep(250);
            }
        }
        throw new IllegalStateException("PostgreSQL never became reachable", last);
    }
}
