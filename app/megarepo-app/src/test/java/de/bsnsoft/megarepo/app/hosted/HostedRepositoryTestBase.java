package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.app.LocalUpstreams;
import de.bsnsoft.megarepo.app.MegaRepoApplication;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The whole application on a real port with a real PostgreSQL, and plain HTTP against it — the
 * requests npm, Maven, twine and curl send. What a client gets to see, down to the text of a
 * refusal, only comes together here.
 *
 * <p>The container and the application are shared by all subclasses; each test uses package
 * and repository names of its own.
 */
@SpringBootTest(
        classes = {MegaRepoApplication.class, LocalUpstreams.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class HostedRepositoryTestBase {

    private static final String DB_USER = "megarepo";
    private static final String DB_PASSWORD = "megarepo";
    private static final String ADMIN_PASSWORD = "hosted-end-to-end-password";

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("megarepo")
                    .withUsername(DB_USER)
                    .withPassword(DB_PASSWORD)
                    .withUrlParam("stringtype", "unspecified")
                    .waitingFor(Wait.forListeningPort());

    private static final Path WORK_DIR = createWorkDir();

    static {
        POSTGRES.start();
        awaitJdbcReady();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> DB_USER);
        registry.add("spring.datasource.password", () -> DB_PASSWORD);
        registry.add("megarepo.security.jwt.secret", () -> "hosted-repository-end-to-end-test-secret");
        registry.add("megarepo.data-directory", () -> directory(WORK_DIR.resolve("data")));
        registry.add("megarepo.blob-stores.default-path", () -> directory(WORK_DIR.resolve("blobs")));
    }

    protected static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private UserJpaRepository users;

    @BeforeEach
    void givenAnAdministratorWithAKnownPassword() {
        var admin = users.findById("admin").orElseThrow();
        admin.setPasswordHash(new BCryptPasswordEncoder(4).encode(ADMIN_PASSWORD));
        admin.setStatus("ACTIVE");
        users.save(admin);
    }

    // ------------------------------------------------------------------ HTTP

    protected record Response(int status, String contentType, String body) {

        public JsonNode json() {
            try {
                return JSON.readTree(body);
            } catch (IOException e) {
                throw new UncheckedIOException(body, e);
            }
        }
    }

    protected Response get(String path, String... headers) {
        return send("GET", path, null, headers);
    }

    protected Response put(String path, byte[] body, String... headers) {
        return send("PUT", path, body, headers);
    }

    protected Response put(String path, String body, String... headers) {
        return send("PUT", path, body.getBytes(StandardCharsets.UTF_8), headers);
    }

    /**
     * A PUT that stalls halfway through its body, does {@code meanwhile}, and then sends the rest.
     * Written to the socket directly, so that it is certain the server has the request by then.
     *
     * @return the status line of the response
     */
    protected String putInterrupted(String path, String body, Runnable meanwhile) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.US_ASCII);
        int half = bytes.length / 2;
        try (Socket socket = new Socket("localhost", port)) {
            OutputStream out = socket.getOutputStream();
            out.write(("PUT " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                    + "Authorization: " + authorization() + "\r\nContent-Length: " + bytes.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.write(bytes, 0, half);
            out.flush();
            Thread.sleep(300);
            meanwhile.run();
            out.write(bytes, half, bytes.length - half);
            out.flush();
            return new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine();
        }
    }

    /** Announces that many bytes, sends half of them and hangs up. */
    protected void sendHalf(String method, String path, int length) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            OutputStream out = socket.getOutputStream();
            out.write((method + " " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                    + "Authorization: " + authorization() + "\r\nContent-Length: " + length + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.write(new byte[length / 2]);
            out.flush();
        }
    }

    /** Begins a download and hangs up. */
    protected void readALittle(String path) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setReceiveBufferSize(10_000);
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                    + "Authorization: " + authorization() + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getInputStream().readNBytes(1000);
        }
    }

    protected Response delete(String path) {
        return send("DELETE", path, null);
    }

    protected Response post(String path, String body, String... headers) {
        return send("POST", path, body.getBytes(StandardCharsets.UTF_8), headers);
    }

    protected Response postJson(String path, Object body) {
        return send("POST", path, json(body), "Content-Type", "application/json");
    }

    protected Response putJson(String path, Object body) {
        return send("PUT", path, json(body), "Content-Type", "application/json");
    }

    /** {@code multipart/form-data}; a {@code byte[]} value becomes a file named {@code filename}. */
    protected Response postForm(String path, String filename, Map<String, Object> fields) {
        var body = new ByteArrayOutputStream();
        fields.forEach((name, value) -> {
            boolean file = value instanceof byte[];
            body.writeBytes(("--boundary\r\nContent-Disposition: form-data; name=\"" + name + "\""
                    + (file ? "; filename=\"" + filename + "\"\r\nContent-Type: application/octet-stream" : "")
                    + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.writeBytes(file ? (byte[]) value : value.toString().getBytes(StandardCharsets.UTF_8));
            body.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        });
        body.writeBytes("--boundary--\r\n".getBytes(StandardCharsets.UTF_8));
        return send("POST", path, body.toByteArray(), "Content-Type", "multipart/form-data; boundary=boundary");
    }

    protected String url(String path) {
        return "http://localhost:" + port + path;
    }

    private Response send(String method, String path, byte[] body, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url(path)))
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body))
                .header("Authorization", authorization());
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), BodyHandlers.ofString());
            return new Response(
                    response.statusCode(),
                    response.headers().firstValue("Content-Type").orElse(null),
                    response.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected static String authorization() {
        return "Basic " + Base64.getEncoder()
                .encodeToString(("admin:" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] json(Object value) {
        try {
            return JSON.writeValueAsBytes(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ fixtures

    /** Creates a hosted repository through the API and returns the attributes it ended up with. */
    protected JsonNode createHosted(String name, String format, Map<String, Object> attributes) {
        Response response = createRepository(name, format, "HOSTED", attributes);
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json().path("attributes");
    }

    protected Response createRepository(String name, String format, String type, Map<String, Object> attributes) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("name", name);
        request.put("format", format);
        request.put("type", type);
        request.put("online", true);
        request.put("blobStoreName", "default");
        request.put("attributes", attributes);
        return postJson("/api/v1/repositories", request);
    }

    /** What {@code npm pack} makes of a package that consists of its package.json. */
    protected static byte[] tarball(Map<String, Object> packageJson) {
        try {
            byte[] content = JSON.writeValueAsBytes(packageJson);
            byte[] header = new byte[512];
            byte[] name = "package/package.json".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(name, 0, header, 0, name.length);
            byte[] size = "%011o".formatted(content.length).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(size, 0, header, 124, size.length);
            header[156] = '0';
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
                gzip.write(header);
                gzip.write(content);
                gzip.write(new byte[512 - content.length % 512 + 1024]);
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    protected static byte[] nupkg(String id, String version) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry(id + ".nuspec"));
                zip.write(("<package><metadata><id>" + id + "</id><version>" + version + "</version>"
                        + "<authors>a</authors><description>d</description></metadata></package>")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ plumbing

    private static Path createWorkDir() {
        try {
            return Files.createTempDirectory("megarepo-hosted-e2e");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String directory(Path path) {
        try {
            return Files.createDirectories(path).toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The port forward of a container can lag behind the server inside it. */
    private static void awaitJdbcReady() {
        long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        while (true) {
            try (Connection ignored = DriverManager.getConnection(POSTGRES.getJdbcUrl(), DB_USER, DB_PASSWORD)) {
                return;
            } catch (SQLException e) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("PostgreSQL never became reachable", e);
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
        }
    }
}
