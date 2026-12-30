package de.bsnsoft.megarepo.app.proxy;

import de.bsnsoft.megarepo.app.LocalUpstreams;
import de.bsnsoft.megarepo.app.MegaRepoApplication;
import de.bsnsoft.megarepo.app.proxy.FaultyUpstream.Fault;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.EnumSource.Mode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a build gets from a group when the upstream of a member misbehaves, seen from
 * outside: real HTTP to the whole application, a real PostgreSQL, and an upstream that
 * really stalls and hangs up.
 *
 * <p>Every request below is the first one for its path. That is where it matters:
 * build tools remember a 404, so an artifact that only the second request finds is not
 * found.
 */
@SpringBootTest(
        classes = {MegaRepoApplication.class, LocalUpstreams.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GroupResolutionEndToEndTest {

    private static final String DB_USER = "megarepo";
    private static final String DB_PASSWORD = "megarepo";
    private static final String ADMIN_PASSWORD = "end-to-end-admin-password";
    private static final String ADMIN = "Basic " + Base64.getEncoder().encodeToString(
            ("admin:" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("megarepo")
                    .withUsername(DB_USER)
                    .withPassword(DB_PASSWORD)
                    .withUrlParam("stringtype", "unspecified")
                    .waitingFor(Wait.forListeningPort());

    private static final Path WORK_DIR = createWorkDir();
    private static final FaultyUpstream UPSTREAM = startUpstream();

    static {
        POSTGRES.start();
        awaitJdbcReady();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> DB_USER);
        registry.add("spring.datasource.password", () -> DB_PASSWORD);
        registry.add("megarepo.security.jwt.secret", () -> "group-resolution-end-to-end-test-secret");
        registry.add("megarepo.security.default-admin-password", () -> ADMIN_PASSWORD);
        registry.add("megarepo.data-directory", () -> WORK_DIR.toString());
        registry.add("megarepo.blob-stores.default-path", () -> WORK_DIR.toString());
        registry.add("megarepo.proxy.read-timeout", () -> "500ms");
        registry.add("megarepo.proxy.retry-on-timeout", () -> "0");
    }

    @LocalServerPort private int port;

    @Autowired private RepositoryJpaRepository repositories;
    @Autowired private GroupMemberJpaRepository groupMembers;
    @Autowired private ComponentJpaRepository components;
    @Autowired private AssetJpaRepository assets;
    @Autowired private MeterRegistry meters;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterAll
    static void stopUpstream() throws IOException {
        UPSTREAM.close();
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, mode = Mode.EXCLUDE, names = "NONE")
    @DisplayName("an internal artifact is found behind a proxy, whatever that proxy's upstream does")
    void internalArtifactIsFoundBehindAFailingProxy(Fault fault) throws Exception {
        String group = group(proxy("maven2", fault), hosted("maven2"));
        String path = "com/acme/internal/1.0/internal-1.0.jar";
        put(hostedOf(group), path, "internal jar");

        HttpResponse<byte[]> response = get(group, path);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).asString().isEqualTo("internal jar");
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, mode = Mode.EXCLUDE, names = "NONE")
    @DisplayName("404 only when every member said so, 502 when one could not be asked")
    void missingArtifactIsOnlyNotFoundIfEveryMemberSaidSo(Fault fault) throws Exception {
        String group = group(proxy("maven2", fault), hosted("maven2"));

        HttpResponse<byte[]> response = get(group, "com/acme/missing/1.0/missing-1.0.jar");

        assertThat(response.statusCode()).isEqualTo(fault == Fault.NOT_FOUND ? 404 : 502);
    }

    @Test
    @DisplayName("merged metadata is served without the failed member, but says so and is not cacheable")
    void incompleteMetadataIsMarked() throws Exception {
        String path = "com/acme/lib/maven-metadata.xml";
        String metadata = """
                <metadata><groupId>com.acme</groupId><artifactId>lib</artifactId>\
                <versioning><versions><version>1.0</version></versions></versioning></metadata>""";
        String broken = proxy("maven2", Fault.SERVER_ERROR);
        String withFailure = group(broken, hosted("maven2"));
        put(hostedOf(withFailure), "com/acme/lib/1.0/lib-1.0.jar", "content");
        put(hostedOf(withFailure), path, metadata);
        String complete = group(proxy("maven2", Fault.NOT_FOUND), hosted("maven2"));
        put(hostedOf(complete), "com/acme/lib/1.0/lib-1.0.jar", "content");
        put(hostedOf(complete), path, metadata);

        HttpResponse<byte[]> incomplete = get(withFailure, path);
        assertThat(incomplete.statusCode()).isEqualTo(200);
        assertThat(incomplete.body()).asString().contains("<version>1.0</version>");
        assertThat(incomplete.headers().firstValue("X-MegaRepo-Incomplete")).contains(broken);
        assertThat(incomplete.headers().firstValue("Cache-Control")).contains("no-store");

        HttpResponse<byte[]> all = get(complete, path);
        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(all.headers().firstValue("X-MegaRepo-Incomplete")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"STALLED_BODY", "CUT_BODY"})
    @DisplayName("half a transfer is neither served nor cached")
    void incompleteTransferIsNeverCached(Fault fault) throws Exception {
        String proxy = proxy("raw", fault);
        String path = "tools/installer.bin";

        assertThat(get(proxy, path).statusCode()).isEqualTo(502);
        assertThat(assets.findByRepositoryIdAndPath(idOf(proxy), path)).isEmpty();

        // The upstream recovers, and the very next request gets the whole file.
        RepositoryEntity repository = repositories.findByName(proxy).orElseThrow();
        repository.setAttributes(Map.of("proxy", Map.of("remoteUrl", UPSTREAM.url(Fault.NONE))));
        repositories.saveAndFlush(repository);

        HttpResponse<byte[]> recovered = get(proxy, path);
        assertThat(recovered.statusCode()).isEqualTo(200);
        assertThat(recovered.body()).isEqualTo(FaultyUpstream.contentOf(path));
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"SILENT", "UNREACHABLE"})
    @DisplayName("an unreachable upstream holds up one request, not every one")
    void unreachableUpstreamIsSkipped(Fault fault) throws Exception {
        String broken = proxy("maven2", fault);
        String group = group(broken, hosted("maven2"));
        List<String> paths = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            paths.add("com/acme/%1$s/1.%2$d/%1$s-1.%2$d.jar".formatted(fault.name().toLowerCase(), i));
        }
        for (String path : paths) {
            put(hostedOf(group), path, "internal jar");
        }

        for (String path : paths) {
            assertThat(get(group, path).statusCode()).isEqualTo(200);
        }

        int asked = paths.stream().mapToInt(UPSTREAM::requestsFor).sum();
        assertThat(asked).isLessThanOrEqualTo(1);
        assertThat(meters.get("megarepo.proxy.upstream.unavailable").tag("repository", broken).gauge().value())
                .isEqualTo(1);

        HttpResponse<byte[]> direct = get(broken, "com/acme/other/1.0/other-1.0.jar");
        assertThat(direct.statusCode()).isEqualTo(502);
        assertThat(direct.body()).asString().contains("The upstream of proxy repository '" + broken + "' is unavailable");
    }

    @Test
    @DisplayName("what is in the cache is served during an outage, even if it has expired")
    void expiredCacheIsServedDuringAnOutage() throws Exception {
        String proxy = proxy("maven2", Fault.NONE);
        String path = "com/acme/cached/1.0/cached-1.0.jar";
        assertThat(get(proxy, path).statusCode()).isEqualTo(200);
        AssetEntity cached = assets.findByRepositoryIdAndPath(idOf(proxy), path).orElseThrow();
        cached.setLastModified(Instant.now().minus(Duration.ofDays(400)));
        assets.saveAndFlush(cached);
        RepositoryEntity repository = repositories.findByName(proxy).orElseThrow();
        repository.setAttributes(Map.of("proxy", Map.of("remoteUrl", UPSTREAM.url(Fault.UNREACHABLE))));
        repositories.saveAndFlush(repository);

        for (int i = 0; i < 3; i++) {
            HttpResponse<byte[]> response = get(proxy, path);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo(FaultyUpstream.contentOf(path));
        }
        assertThat(meters.get("megarepo.proxy.upstream.skipped").tag("repository", proxy).counter().count())
                .isEqualTo(2);
    }

    /**
     * Different files of one new version, as pip and NuGet request them. The
     * component has no namespace, which is what V1's constraint did not cover.
     */
    @Test
    @DisplayName("20 files of a new version, requested at once: 20 correct answers, one component")
    void concurrentFirstRequestsForOneComponent() throws Exception {
        String group = group(hosted("pypi"), proxy("pypi", Fault.NONE));
        List<String> paths = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            paths.add("packages/numpy-2.0.0-cp3%02d-none-any.whl".formatted(i));
        }

        List<HttpResponse<byte[]>> responses = getAll(group, paths);

        for (int i = 0; i < paths.size(); i++) {
            assertThat(responses.get(i).statusCode()).as(paths.get(i)).isEqualTo(200);
            assertThat(responses.get(i).body()).isEqualTo(FaultyUpstream.contentOf(paths.get(i)));
        }
        UUID proxyId = idOf(proxyOf(group));
        assertThat(components.countByRepositoryId(proxyId)).isEqualTo(1);
        assertThat(assets.findByRepositoryId(proxyId, Pageable.unpaged()).getContent())
                .hasSize(20)
                .extracting(AssetEntity::getComponentId)
                .doesNotContainNull()
                .containsOnly(components.findByRepositoryIdAndNamespaceAndName(proxyId, null, "numpy")
                        .getFirst().getId());
    }

    @Test
    @DisplayName("20 requests for one file: 20 correct answers, one row")
    void concurrentFirstRequestsForOneFile() throws Exception {
        String group = group(hosted("npm"), proxy("npm", Fault.NONE));
        String path = "lodash/-/lodash-4.17.21.tgz";
        String[] twenty = new String[20];
        Arrays.fill(twenty, path);

        for (HttpResponse<byte[]> response : getAll(group, List.of(twenty))) {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo(FaultyUpstream.contentOf(path));
        }

        UUID proxyId = idOf(proxyOf(group));
        assertThat(components.countByRepositoryId(proxyId)).isEqualTo(1);
        assertThat(assets.countByRepositoryId(proxyId)).isEqualTo(1);
    }

    @Test
    @DisplayName("a group inside a group resolves, also when the two contain each other")
    void nestedGroupsResolve() throws Exception {
        String inner = group(proxy("maven2", Fault.NOT_FOUND), hosted("maven2"));
        String outer = group(hosted("maven2"), inner);
        addMember(inner, outer, 2);
        String inInner = "com/acme/inner/1.0/inner-1.0.jar";
        String inOuter = "com/acme/outer/1.0/outer-1.0.jar";
        put(hostedOf(inner), inInner, "in the inner group");
        put(hostedOf(outer), inOuter, "in the outer group");

        assertThat(get(outer, inInner).body()).asString().isEqualTo("in the inner group");
        assertThat(get(inner, inOuter).body()).asString().isEqualTo("in the outer group");
        assertThat(get(outer, "com/acme/none/1.0/none-1.0.jar").statusCode()).isEqualTo(404);
    }

    // ── Fixture ─────────────────────────────────────────────────────────────

    private final Map<String, String> proxyByGroup = new HashMap<>();
    private final Map<String, String> hostedByGroup = new HashMap<>();

    private String proxy(String format, Fault fault) {
        return repository(format, "PROXY", Map.of("proxy", Map.of("remoteUrl", UPSTREAM.url(fault))));
    }

    private String hosted(String format) {
        return repository(format, "HOSTED", Map.of());
    }

    private String group(String... members) {
        String format = repositories.findByName(members[0]).orElseThrow().getFormat();
        String group = repository(format, "GROUP", Map.of());
        for (int i = 0; i < members.length; i++) {
            addMember(group, members[i], i);
            String type = repositories.findByName(members[i]).orElseThrow().getType();
            if ("PROXY".equals(type)) {
                proxyByGroup.put(group, members[i]);
            } else if ("HOSTED".equals(type)) {
                hostedByGroup.put(group, members[i]);
            }
        }
        return group;
    }

    private void addMember(String group, String member, int position) {
        var entity = new GroupMemberEntity();
        entity.setGroupRepoId(idOf(group));
        entity.setMemberRepoId(idOf(member));
        entity.setSortOrder(position);
        groupMembers.saveAndFlush(entity);
    }

    private String proxyOf(String group) {
        return proxyByGroup.get(group);
    }

    private String hostedOf(String group) {
        return hostedByGroup.get(group);
    }

    /** Written to the database directly: the API refuses upstreams on the loopback interface. */
    private String repository(String format, String type, Map<String, Object> attributes) {
        var repository = new RepositoryEntity();
        repository.setName(type.toLowerCase() + "-" + UUID.randomUUID());
        repository.setFormat(format);
        repository.setType(type);
        repository.setOnline(true);
        repository.setBlobStoreName("default");
        repository.setAttributes(attributes);
        repository.setCreatedAt(Instant.now());
        repository.setUpdatedAt(Instant.now());
        return repositories.saveAndFlush(repository).getName();
    }

    private UUID idOf(String repository) {
        return repositories.findByName(repository).orElseThrow().getId();
    }

    // ── HTTP ────────────────────────────────────────────────────────────────

    private HttpResponse<byte[]> get(String repository, String path) throws Exception {
        return http.send(request(repository, path).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private List<HttpResponse<byte[]>> getAll(String repository, List<String> paths) {
        List<CompletableFuture<HttpResponse<byte[]>>> running = paths.stream()
                .map(path -> http.sendAsync(
                        request(repository, path).build(), HttpResponse.BodyHandlers.ofByteArray()))
                .toList();
        return running.stream().map(CompletableFuture::join).toList();
    }

    private void put(String repository, String path, String content) throws Exception {
        HttpResponse<Void> response = http.send(
                request(repository, path).PUT(HttpRequest.BodyPublishers.ofString(content)).build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(response.statusCode()).isEqualTo(201);
    }

    private HttpRequest.Builder request(String repository, String path) {
        return HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/repository/" + repository + "/" + path))
                .header("Authorization", ADMIN)
                .timeout(Duration.ofSeconds(30));
    }

    // ── Plumbing ────────────────────────────────────────────────────────────

    private static FaultyUpstream startUpstream() {
        try {
            return new FaultyUpstream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path createWorkDir() {
        try {
            return Files.createTempDirectory("megarepo-group-resolution-e2e");
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create the test working directory", e);
        }
    }

    private static void awaitJdbcReady() {
        long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        SQLException last = null;
        while (System.nanoTime() < deadline) {
            try (Connection ignored =
                    DriverManager.getConnection(POSTGRES.getJdbcUrl(), DB_USER, DB_PASSWORD)) {
                return;
            } catch (SQLException e) {
                last = e;
                try {
                    Thread.sleep(250);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting for PostgreSQL", interrupted);
                }
            }
        }
        throw new IllegalStateException("PostgreSQL container never became reachable", last);
    }
}
