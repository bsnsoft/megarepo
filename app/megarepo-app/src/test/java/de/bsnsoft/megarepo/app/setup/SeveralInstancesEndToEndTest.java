package de.bsnsoft.megarepo.app.setup;

import de.bsnsoft.megarepo.app.MegaRepoApplication;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Two instances with one database and one data directory. {@code test-projects/environment-test/instances.py}
 * does more of it, with separate processes and with S3.
 */
@Testcontainers
@Timeout(300)
class SeveralInstancesEndToEndTest {

    private static final String PASSWORD = "several-instances-admin";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine").withUrlParam("stringtype", "unspecified");

    @TempDir
    private static Path data;

    private static JdbcTemplate database;
    private static ConfigurableApplicationContext one;
    private static ConfigurableApplicationContext other;

    /** The first attempt runs out of disk space, in the middle of the default repositories. */
    @BeforeAll
    static void start() {
        database = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        // Where Docker runs in a virtual machine, the port may be reachable a moment later.
        Flyway.configure().dataSource(database.getDataSource()).placeholderReplacement(false)
                .connectRetries(30).connectRetriesInterval(1).load().migrate();
        database.execute("CREATE FUNCTION disk_full() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$BEGIN RAISE EXCEPTION 'No space left on device'; END$$");
        database.execute("CREATE TRIGGER disk_full BEFORE INSERT ON repositories FOR EACH ROW "
                + "WHEN (NEW.name = 'raw-hosted') EXECUTE FUNCTION disk_full()");
        assertThatThrownBy(SeveralInstancesEndToEndTest::startInstance)
                .hasStackTraceContaining("No space left on device");
        assertThat(count("repositories")).as("nothing half done").isZero();
        assertThat(count("blob_stores WHERE name <> 'default'")).isZero();
        database.execute("DROP TRIGGER disk_full ON repositories");

        var first = CompletableFuture.supplyAsync(SeveralInstancesEndToEndTest::startInstance);
        other = startInstance();
        one = first.join();
    }

    private static ConfigurableApplicationContext startInstance() {
        return new SpringApplicationBuilder(MegaRepoApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--megarepo.data-directory=" + data,
                "--megarepo.security.default-admin-password=" + PASSWORD);
    }

    @AfterAll
    static void stop() {
        for (ConfigurableApplicationContext instance : new ConfigurableApplicationContext[] {one, other}) {
            if (instance != null) {
                instance.close();
            }
        }
    }

    private static long count(String from) {
        return database.queryForObject("SELECT count(*) FROM " + from, Long.class);
    }

    private static HttpResponse<String> send(
            ConfigurableApplicationContext instance, String method, String path, String contentType, String body)
            throws Exception {
        String port = instance.getEnvironment().getProperty("local.server.port");
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Basic "
                            + Base64.getEncoder().encodeToString(("admin:" + PASSWORD).getBytes()))
                    .header("Content-Type", contentType)
                    .method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    @DisplayName("both have started at once, on an empty database, and there is one set of default repositories")
    void defaultRepositories() {
        assertThat(count("repositories")).isEqualTo(17);
        assertThat(count("group_members")).isEqualTo(11);
    }

    @Test
    @DisplayName("a blob store that one has created can be used by the other at once, and again after it was created anew")
    void blobStoreOfTheOther() throws Exception {
        String blobStore = "{\"name\": \"shared\", \"path\": \"blobs/%s\"}";
        String repository = """
                {"name": "shared", "format": "raw", "type": "HOSTED", "online": true, "blobStoreName": "shared", "attributes": {}}
                """;
        for (String directory : new String[] {"first", "second"}) {
            assertThat(send(one, "POST", "/api/v1/blobstores/file", "application/json", blobStore.formatted(directory))
                    .statusCode()).isEqualTo(201);
            assertThat(send(one, "POST", "/api/v1/repositories", "application/json", repository).statusCode()).isEqualTo(201);
            // Every 30 seconds by itself. What it does not know at all, it looks up when it needs it.
            if (directory.equals("second")) {
                other.getBean(BlobStoreSettings.class).refresh();
            }

            var stored = send(other, "PUT", "/repository/shared/" + directory + ".txt", "text/plain", directory);
            assertThat(stored.statusCode()).as(stored.body()).isEqualTo(201);
            assertThat(send(one, "GET", "/repository/shared/" + directory + ".txt", "text/plain", "").body())
                    .isEqualTo(directory);
            assertThat(other.getBean(BlobStoreManager.class).directory("shared"))
                    .contains(data.resolve("blobs").resolve(directory));

            assertThat(send(one, "DELETE", "/api/v1/repositories/shared", "text/plain", "").statusCode()).isEqualTo(204);
            assertThat(send(one, "DELETE", "/api/v1/blobstores/shared", "text/plain", "").statusCode()).isEqualTo(204);
        }

        other.getBean(BlobStoreSettings.class).refresh();
        assertThat(other.getBean(BlobStoreManager.class).directory("shared")).as("deleted").isEmpty();
    }
}
