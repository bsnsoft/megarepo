package de.bsnsoft.megarepo.app;

import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.auth.JwtSigningSecret;
import de.bsnsoft.megarepo.security.setup.AdminPasswordSetup;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No installation answers to credentials from the public source, and none is locked
 * out on the way there: the real application, started the way an operator starts it,
 * against a real database.
 *
 * <p>The application is started by hand instead of with {@code @SpringBootTest},
 * because starting it — for the first time, again, and over an older database — is
 * what is being tested.
 */
@ExtendWith(OutputCaptureExtension.class)
class DefaultCredentialsEndToEndTest {

    private static final String DB_USER = "megarepo";
    private static final String DB_PASSWORD = "megarepo";

    private static final String OLD_DEFAULT = "admin123";

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("megarepo")
                    .withUsername(DB_USER)
                    .withPassword(DB_PASSWORD)
                    .withUrlParam("stringtype", "unspecified")
                    .waitingFor(Wait.forListeningPort());

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    Path dataDirectory;

    @BeforeAll
    static void startDatabase() throws InterruptedException {
        POSTGRES.start();
        awaitJdbcReady();
    }

    @Test
    @DisplayName("new installation: only the password in the file works, until it is changed")
    void newInstallation(CapturedOutput output) throws Exception {
        String jdbcUrl = freshDatabase("credentials_new");
        Path passwordFile = dataDirectory.resolve("admin.password");
        String token;
        String password;

        try (ConfigurableApplicationContext app = start(jdbcUrl)) {
            password = Files.readString(passwordFile).strip();

            assertThat(login(app, "admin", OLD_DEFAULT).statusCode()).isEqualTo(401);
            assertThat(login(app, "anonymous", OLD_DEFAULT).statusCode()).isEqualTo(401);
            // Guests still get in: a missing file is a 404 for them, not a 401.
            assertThat(send(app, "GET", "/repository/raw-hosted/nothing-here", null, null).statusCode())
                    .isEqualTo(404);

            HttpResponse<String> login = login(app, "admin", password);
            assertThat(login.statusCode()).isEqualTo(200);
            token = "Bearer " + token(login);

            // The web UI insists on a change because of this status. The API and Basic
            // Auth do not, or the scripts of an existing installation would break.
            assertThat(ownStatus(app, basic("admin", password))).isEqualTo("CHANGE_PASSWORD");
            assertThat(send(app, "GET", "/api/v1/repositories", basic("admin", password), null).statusCode())
                    .isEqualTo(200);

            assertThat(changePassword(app, token, password, OLD_DEFAULT)).isEqualTo(400);
            assertThat(changePassword(app, token, password, password)).isEqualTo(400);
            assertThat(ownStatus(app, token)).isEqualTo("CHANGE_PASSWORD");
            assertThat(passwordFile).exists();

            assertThat(changePassword(app, token, password, "a-password-of-my-own")).isEqualTo(204);
            assertThat(send(app, "GET", "/api/v1/security/users/me", token, null).statusCode())
                    .as("a token from before the change")
                    .isEqualTo(401);
            token = "Bearer " + token(login(app, "admin", "a-password-of-my-own"));
            assertThat(ownStatus(app, token)).isEqualTo("ACTIVE");
            assertThat(passwordFile).doesNotExist();
            assertThat(login(app, "admin", password).statusCode()).isEqualTo(401);
        }

        assertThat(output).contains(passwordFile.toString()).doesNotContain(password);
        // Everything above was in place before the first request could be answered.
        assertThat(output.toString().indexOf(passwordFile.toString()))
                .isPositive()
                .isLessThan(output.toString().indexOf("Tomcat started on port"));

        // A setting added later does not overwrite the password, and the generated JWT
        // secret is still the same one.
        try (ConfigurableApplicationContext app =
                start(jdbcUrl, "--megarepo.security.default-admin-password=set-too-late")) {
            assertThat(login(app, "admin", "a-password-of-my-own").statusCode()).isEqualTo(200);
            assertThat(login(app, "admin", "set-too-late").statusCode()).isEqualTo(401);
            assertThat(ownStatus(app, token)).isEqualTo("ACTIVE");
        }
    }

    @Test
    @DisplayName("existing installation: the old login keeps working but has to be changed")
    void existingInstallation(CapturedOutput output) throws Exception {
        String jdbcUrl = freshDatabase("credentials_existing");
        Flyway.configure()
                .dataSource(jdbcUrl, DB_USER, DB_PASSWORD)
                .locations("classpath:db/migration")
                .placeholderReplacement(false)
                .target(MigrationVersion.fromVersion("19"))
                .load()
                .migrate();
        execute(jdbcUrl, "INSERT INTO repositories (name, format, type, blob_store_name) "
                + "VALUES ('in-use', 'raw', 'HOSTED', 'default')");

        // What an old docker-compose.prod.yml passes when nobody has filled in .env.
        try (ConfigurableApplicationContext app = start(jdbcUrl,
                "--megarepo.security.default-admin-password=admin123",
                "--megarepo.security.jwt.secret=change-me-in-production")) {
            HttpResponse<String> login = login(app, "admin", OLD_DEFAULT);
            assertThat(login.statusCode()).isEqualTo(200);
            assertThat(ownStatus(app, "Bearer " + token(login))).isEqualTo("CHANGE_PASSWORD");
            assertThat(login(app, "anonymous", OLD_DEFAULT).statusCode()).isEqualTo(401);
        }
        assertThat(output).contains("SECURITY WARNING");
        assertThat(dataDirectory.resolve("admin.password")).doesNotExist();

        // Once the operator sets a password, it is applied.
        try (ConfigurableApplicationContext app =
                start(jdbcUrl, "--megarepo.security.default-admin-password=chosen-by-the-operator")) {
            assertThat(login(app, "admin", OLD_DEFAULT).statusCode()).isEqualTo(401);
            HttpResponse<String> login = login(app, "admin", "chosen-by-the-operator");
            assertThat(login.statusCode()).isEqualTo(200);
            assertThat(ownStatus(app, "Bearer " + token(login))).isEqualTo("ACTIVE");
        }
    }

    /**
     * Only the two components are run in parallel, not whole applications: what has to
     * hold is that the database serialises them.
     */
    @Test
    @DisplayName("instances starting at the same time agree on one password and one JWT secret")
    void instancesStartingTogether() throws Exception {
        String jdbcUrl = freshDatabase("credentials_parallel");
        int instances = 4;

        try (ConfigurableApplicationContext app =
                start(jdbcUrl, "--megarepo.security.default-admin-password=not-the-subject-here")) {
            UserJpaRepository users = app.getBean(UserJpaRepository.class);
            InstanceSecretJpaRepository secrets = app.getBean(InstanceSecretJpaRepository.class);
            PasswordEncoder encoder = app.getBean(PasswordEncoder.class);
            PlatformTransactionManager transactions = app.getBean(PlatformTransactionManager.class);

            execute(jdbcUrl, "UPDATE users SET password_hash = '!initial-password-pending' WHERE user_id = 'admin'");
            execute(jdbcUrl, "DELETE FROM instance_secrets");

            inParallel(instances, i -> {
                String directory = dataDirectory.resolve("instance-" + i).toString();
                new AdminPasswordSetup("", directory, users, secrets, encoder, transactions)
                        .afterSingletonsInstantiated();
                return null;
            });

            List<String> passwords = new ArrayList<>();
            for (int i = 0; i < instances; i++) {
                Path file = dataDirectory.resolve("instance-" + i).resolve("admin.password");
                if (Files.exists(file)) {
                    passwords.add(Files.readString(file).strip());
                }
            }
            assertThat(passwords).hasSize(1);
            assertThat(encoder.matches(
                            passwords.get(0), users.findById("admin").orElseThrow().getPasswordHash()))
                    .isTrue();

            List<String> jwtSecrets = inParallel(instances, i -> new JwtSigningSecret("", secrets).value());
            assertThat(jwtSecrets).hasSize(instances);
            assertThat(jwtSecrets.stream().distinct()).hasSize(1);
        }
    }

    // ── Application ─────────────────────────────────────────────────────

    private ConfigurableApplicationContext start(String jdbcUrl, String... extraArguments) {
        List<String> arguments = new ArrayList<>(List.of(
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--spring.datasource.url=" + jdbcUrl,
                "--spring.datasource.username=" + DB_USER,
                "--spring.datasource.password=" + DB_PASSWORD,
                "--megarepo.data-directory=" + dataDirectory));
        arguments.addAll(List.of(extraArguments));
        return SpringApplication.run(MegaRepoApplication.class, arguments.toArray(String[]::new));
    }

    private static HttpResponse<String> login(ConfigurableApplicationContext app, String user, String password)
            throws IOException, InterruptedException {
        return send(app, "POST", "/api/v1/security/auth/login", null,
                "{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, password));
    }

    private static int changePassword(
            ConfigurableApplicationContext app, String authorization, String current, String next)
            throws IOException, InterruptedException {
        return send(app, "PUT", "/api/v1/security/users/me/change-password", authorization,
                "{\"currentPassword\":\"%s\",\"password\":\"%s\"}".formatted(current, next)).statusCode();
    }

    private static String ownStatus(ConfigurableApplicationContext app, String authorization)
            throws IOException, InterruptedException {
        HttpResponse<String> me = send(app, "GET", "/api/v1/security/users/me", authorization, null);
        assertThat(me.statusCode()).isEqualTo(200);
        return field(me, "status");
    }

    private static HttpResponse<String> send(
            ConfigurableApplicationContext app, String method, String path, String authorization, String body)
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
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static String token(HttpResponse<String> login) {
        return field(login, "token");
    }

    private static String field(HttpResponse<String> response, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(response.body());
        assertThat(matcher.find()).as("%s in %s", name, response.body()).isTrue();
        return matcher.group(1);
    }

    // ── Parallel starts ─────────────────────────────────────────────────

    private interface Start<T> {
        T run(int instance) throws Exception;
    }

    private static <T> List<T> inParallel(int instances, Start<T> start) throws Exception {
        CyclicBarrier together = new CyclicBarrier(instances);
        try (ExecutorService executor = Executors.newFixedThreadPool(instances)) {
            List<Callable<T>> tasks = new ArrayList<>();
            for (int i = 0; i < instances; i++) {
                int instance = i;
                tasks.add(() -> {
                    together.await();
                    return start.run(instance);
                });
            }
            List<T> results = new ArrayList<>();
            for (Future<T> result : executor.invokeAll(tasks)) {
                results.add(result.get());
            }
            return results;
        }
    }

    // ── Database ────────────────────────────────────────────────────────

    private static String freshDatabase(String name) throws SQLException {
        execute(POSTGRES.getJdbcUrl(), "DROP DATABASE IF EXISTS " + name);
        execute(POSTGRES.getJdbcUrl(), "CREATE DATABASE " + name);
        return "jdbc:postgresql://%s:%d/%s?stringtype=unspecified".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), name);
    }

    private static void execute(String jdbcUrl, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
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
