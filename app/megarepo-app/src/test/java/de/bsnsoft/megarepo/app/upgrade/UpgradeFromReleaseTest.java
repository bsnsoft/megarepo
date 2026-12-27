package de.bsnsoft.megarepo.app.upgrade;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.app.MegaRepoApplication;
import de.bsnsoft.megarepo.database.config.SchemaNewerThanApplicationException;
import de.bsnsoft.megarepo.repository.assets.BlobStoreCheck;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An installation of a released version survives the upgrade to this one.
 *
 * <p>Every directory below {@code src/test/resources/upgrade} is such an installation,
 * recorded by {@code test-projects/upgrade-test/create-snapshot.sh}: the database, the
 * data directory, and what the old version answered. The test starts the application on a
 * copy and asks again.
 *
 * <p><b>If this test fails after a deliberate change</b>, for example a renamed field,
 * the users of the released version will notice the same difference. Describe it in
 * {@code docs/upgrade-guide.md}, then say so in {@link #INTENDED}. Do not edit the
 * recorded files: they are what is out there. A checksum mismatch reported by Flyway
 * means that a released migration was edited, which breaks every existing installation.
 */
@ExtendWith(OutputCaptureExtension.class)
class UpgradeFromReleaseTest {

    /** Differences that are described in the upgrade guide, as the start of a reported line. */
    private static final List<String> INTENDED = List.of();

    private static final String DB_USER = "megarepo";
    private static final String DB_PASSWORD = "megarepo";
    private static final List<String> ENTRY_KEYS = List.of("id", "userId", "repositoryId", "name", "ruleType");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("megarepo")
                    .withUsername(DB_USER)
                    .withPassword(DB_PASSWORD)
                    .withUrlParam("stringtype", "unspecified")
                    .waitingFor(Wait.forListeningPort());

    @TempDir
    Path dataDirectory;

    private ConfigurableApplicationContext app;

    @BeforeAll
    static void startDatabase() throws InterruptedException {
        POSTGRES.start();
        awaitJdbcReady();
    }

    static List<Named<Path>> releases() throws Exception {
        try (Stream<Path> directories =
                Files.list(Path.of(UpgradeFromReleaseTest.class.getResource("/upgrade").toURI()))) {
            return directories.filter(Files::isDirectory).sorted()
                    .map(directory -> Named.of(directory.getFileName().toString(), directory))
                    .toList();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("releases")
    @DisplayName("nothing is lost and nobody is locked out")
    void upgrade(Path release, CapturedOutput output) throws Exception {
        JsonNode old = JSON.readTree(release.resolve("expected.json").toFile());
        String jdbcUrl = restore(release);
        Map<String, Long> rowsBefore = countRows(jdbcUrl);
        assertThat(rowsBefore.get("assets")).isPositive();

        app = start(jdbcUrl);
        try (ConfigurableApplicationContext running = app) {
            Flyway flyway = running.getBean(Flyway.class);
            assertThat(flyway.getConfiguration().getIgnoreMigrationPatterns()).isEmpty();
            assertThat(flyway.info().all())
                    .extracting(MigrationInfo::getState)
                    .allMatch(state -> state.isApplied() && !state.isFailed());

            assertThat(get("/actuator/health", null, null).statusCode()).isEqualTo(200);

            String admin = basic("admin", old.get("adminPassword").asText());
            everybodyLogsInAsBefore(old);
            everythingIsAnsweredAsBefore(old, admin);
            everyArtifactIsTheSame(old, admin);
            for (JsonNode refused : old.get("refused")) {
                assertThat(get(refused.asText(), admin, null).statusCode())
                        .as("%s is still refused", refused).isEqualTo(403);
            }
            publishingWorks(old);
            permissionsAreEnforcedAsBefore(old, admin, output);
            theCheckOfTheBlobStoresIsRight(running, jdbcUrl);
            everyArtifactIsTheSame(old, admin);
        }

        Map<String, Long> rowsAfter = countRows(jdbcUrl);
        rowsBefore.forEach((table, rows) -> assertThat(rowsAfter)
                .as("rows of table %s", table)
                .hasEntrySatisfying(table, now -> assertThat(now).isGreaterThanOrEqualTo(rows)));
        assertThat(output).doesNotContain("cannot be downloaded", "are not in the data directory");
    }

    @Test
    @DisplayName("a database migrated by a newer version is refused with an explanation")
    void newerDatabase(CapturedOutput output) throws Exception {
        execute(POSTGRES.getJdbcUrl(), "DROP DATABASE IF EXISTS upgrade_newer");
        execute(POSTGRES.getJdbcUrl(), "CREATE DATABASE upgrade_newer");
        String jdbcUrl = jdbcUrl("upgrade_newer");
        Flyway.configure()
                .dataSource(jdbcUrl, DB_USER, DB_PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false)
                .load()
                .migrate();
        execute(jdbcUrl, "INSERT INTO flyway_schema_history "
                + "SELECT 1000, '999', 'from the future', type, 'V999.sql', 1, installed_by, now(), 1, true "
                + "FROM flyway_schema_history WHERE installed_rank = 1");

        assertThatThrownBy(() -> start(jdbcUrl))
                .hasRootCauseInstanceOf(SchemaNewerThanApplicationException.class);
        assertThat(output)
                .contains("APPLICATION FAILED TO START")
                .contains("version 999 (from the future)")
                .contains("first restore the backup");
    }

    private void everybodyLogsInAsBefore(JsonNode old) throws Exception {
        assertThat(login("admin", old.get("adminPassword").asText())).isEqualTo(200);
        assertThat(login("admin", "admin123")).as("the password that was replaced").isEqualTo(401);
        for (Map.Entry<String, JsonNode> user : old.get("users").properties()) {
            boolean active = "deployer".equals(user.getKey());
            assertThat(login(user.getKey(), user.getValue().asText()))
                    .as("login of %s", user.getKey()).isEqualTo(active ? 200 : 401);
        }
    }

    private void everythingIsAnsweredAsBefore(JsonNode old, String admin) throws Exception {
        List<String> differences = new ArrayList<>();
        for (Map.Entry<String, JsonNode> answer : old.get("answers").properties()) {
            String path = answer.getKey();
            HttpResponse<byte[]> response = get(path, admin, null);
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            JsonNode now = JSON.readTree(response.body());
            // Components and assets come in pages; the snapshot is smaller than one.
            compare(path, answer.getValue(), now.has("items") ? now.get("items") : now, differences);
        }
        differences.removeIf(difference -> INTENDED.stream().anyMatch(difference::startsWith));
        assertThat(differences).as("lost or changed since %s", old.get("version")).isEmpty();
    }

    /** Reports what {@code now} lacks. Fields and entries that were not there before are fine. */
    private static void compare(String at, JsonNode before, JsonNode now, List<String> differences) {
        if (before.isObject() && now.isObject()) {
            before.properties().forEach(field -> {
                if (now.has(field.getKey())) {
                    compare(at + " " + field.getKey(), field.getValue(), now.get(field.getKey()), differences);
                } else {
                    differences.add(at + " " + field.getKey() + " is gone, was " + field.getValue());
                }
            });
        } else if (before.isArray() && now.isArray() && before.isEmpty()) {
            // Whatever is in there now was not there before.
            return;
        } else if (before.isArray() && now.isArray() && before.get(0).isObject()) {
            String key = ENTRY_KEYS.stream().filter(before.get(0)::has).findFirst().orElseThrow();
            Map<String, JsonNode> byKey = new TreeMap<>();
            now.forEach(entry -> byKey.put(entry.path(key).asText(), entry));
            before.forEach(entry -> {
                String name = entry.get(key).asText();
                if (byKey.containsKey(name)) {
                    compare(at + " " + name, entry, byKey.get(name), differences);
                } else {
                    differences.add(at + " " + name + " is gone");
                }
            });
        } else if (!before.equals(now)) {
            differences.add(at + " was " + before + ", is " + now);
        }
    }

    private void everyArtifactIsTheSame(JsonNode old, String admin) throws Exception {
        for (JsonNode download : old.get("downloads")) {
            String path = download.get("path").asText();
            HttpResponse<byte[]> response = get(path, admin, download.path("accept").asText(null));
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(response.body())))
                    .as("content of %s", path)
                    .isEqualTo(download.get("sha256").asText());
        }
    }

    private void publishingWorks(JsonNode old) throws Exception {
        String path = "/repository/team-files/after-the-upgrade.txt";
        String deployer = basic("deployer", old.get("users").get("deployer").asText());
        assertThat(send("PUT", path, deployer, null, "new").statusCode()).isBetween(200, 201);
        assertThat(get(path, deployer, null).body()).isEqualTo("new".getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Before 0.12.0 nobody could enforce them. The roles of such an installation were never tried
     * out, so only an administrator may start to. Once enforced, they must not be dropped.
     */
    private void permissionsAreEnforcedAsBefore(JsonNode old, String admin, CapturedOutput output) throws Exception {
        String path = "/api/v1/security/repository-permissions";
        boolean before = old.get("answers").path(path).path("enforced").asBoolean(false);
        assertThat(JSON.readTree(get(path, admin, null).body()).get("enforced").asBoolean()).isEqualTo(before);
        if (!before) {
            assertThat(output).contains("Repository permissions are not enforced");
        }
    }

    /** It names the files nobody needs, and people delete what it names. */
    private void theCheckOfTheBlobStoresIsRight(ConfigurableApplicationContext running, String jdbcUrl)
            throws Exception {
        Path stores = dataDirectory.resolve("blobs");
        Map<String, Set<String>> filesBefore = blobFiles(stores);
        assertThat(filesBefore.values().stream().mapToInt(Set::size).sum()).isGreaterThan(20);

        var check = running.getBean(BlobStoreCheck.class);
        check.run();

        Set<String> used = usedBlobs(jdbcUrl);
        for (BlobStoreCheck.Finding finding : check.findings()) {
            Set<String> files = filesBefore.getOrDefault(finding.blobStore(), Set.of());
            long orphans = files.stream().filter(file -> !used.contains(finding.blobStore() + "@" + file)).count();
            assertThat(finding.report().blobs()).as("files in %s", finding.blobStore()).isEqualTo(files.size());
            assertThat(finding.report().orphanedBlobs()).as("orphans in %s", finding.blobStore()).isEqualTo(orphans);
            assertThat(finding.report().assetsWithoutContent()).as("missing in %s", finding.blobStore()).isZero();
            assertThat(finding.report().remainsRemoved()).as("remains in %s", finding.blobStore()).isZero();
            assertThat(finding.report().foreignExamples()).as("unknown in %s", finding.blobStore()).isEmpty();
        }
        assertThat(blobFiles(stores)).as("nothing is deleted without being asked").isEqualTo(filesBefore);
    }

    /** The ids of the blobs by blob store. They are aged, because the check leaves out new files. */
    private static Map<String, Set<String>> blobFiles(Path stores) throws IOException {
        var blobs = new TreeMap<String, Set<String>>();
        try (Stream<Path> files = Files.walk(stores)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofDays(3))));
                Path name = stores.relativize(file);
                if (name.toString().endsWith(".bytes")) {
                    String id = name.subpath(2, name.getNameCount()).toString();
                    blobs.computeIfAbsent(name.getName(0).toString(), store -> new TreeSet<>())
                            .add(id.substring(0, id.length() - ".bytes".length()));
                }
            }
        }
        return blobs;
    }

    private static Set<String> usedBlobs(String jdbcUrl) throws SQLException {
        var used = new TreeSet<String>();
        try (Connection connection = DriverManager.getConnection(jdbcUrl, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT blob_ref FROM assets WHERE blob_ref IS NOT NULL")) {
            while (result.next()) {
                used.add(result.getString(1));
            }
        }
        return used;
    }

    private ConfigurableApplicationContext start(String jdbcUrl) {
        return SpringApplication.run(MegaRepoApplication.class,
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--spring.datasource.url=" + jdbcUrl,
                "--spring.datasource.username=" + DB_USER,
                "--spring.datasource.password=" + DB_PASSWORD,
                "--megarepo.data-directory=" + dataDirectory);
    }

    // ── HTTP ────────────────────────────────────────────────────────────

    private int login(String user, String password) throws Exception {
        return send("POST", "/api/v1/security/auth/login", null, null,
                "{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, password)).statusCode();
    }

    private HttpResponse<byte[]> get(String path, String authorization, String accept) throws Exception {
        return send("GET", path, authorization, accept, null);
    }

    private HttpResponse<byte[]> send(String method, String path, String authorization, String accept, String body)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (accept != null) {
            request.header("Accept", accept);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    // ── Restoring the snapshot ──────────────────────────────────────────

    private String restore(Path release) throws Exception {
        String database = "upgrade_" + release.getFileName().toString().replaceAll("[^a-z0-9]", "_");
        execute(POSTGRES.getJdbcUrl(), "DROP DATABASE IF EXISTS " + database);
        execute(POSTGRES.getJdbcUrl(), "CREATE DATABASE " + database);
        String jdbcUrl = jdbcUrl(database);
        execute(jdbcUrl, Files.readString(release.resolve("database.sql")));

        try (InputStream file = Files.newInputStream(release.resolve("blobs.zip"));
             ZipInputStream zip = new ZipInputStream(file)) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                Path target = dataDirectory.resolve(entry.getName()).normalize();
                assertThat(target).startsWithRaw(dataDirectory);
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(zip, target);
                }
            }
        }
        return jdbcUrl;
    }

    private static String jdbcUrl(String database) {
        return "jdbc:postgresql://%s:%d/%s?stringtype=unspecified".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
    }

    private static Map<String, Long> countRows(String jdbcUrl) throws SQLException {
        Map<String, Long> rows = new TreeMap<>();
        try (Connection connection = DriverManager.getConnection(jdbcUrl, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("""
                     SELECT tablename, (xpath('/row/n/text()', query_to_xml(
                                format('SELECT count(*) AS n FROM public.%I', tablename), false, true, '')))[1]::text
                     FROM pg_tables WHERE schemaname = 'public'""")) {
            while (result.next()) {
                rows.put(result.getString(1), result.getLong(2));
            }
        }
        return rows;
    }

    private static void execute(String jdbcUrl, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.setEscapeProcessing(false);
            statement.execute(sql);
        }
    }

    /** The port forward of a VM-based Docker can lag behind the container's readiness. */
    private static void awaitJdbcReady() throws InterruptedException {
        SQLException last = null;
        for (int attempt = 0; attempt < 480; attempt++) {
            try {
                execute(POSTGRES.getJdbcUrl(), "SELECT 1");
                return;
            } catch (SQLException e) {
                last = e;
                Thread.sleep(250);
            }
        }
        throw new IllegalStateException("PostgreSQL never became reachable", last);
    }
}
