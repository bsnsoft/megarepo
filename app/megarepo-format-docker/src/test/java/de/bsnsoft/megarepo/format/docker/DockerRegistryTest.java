package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.EmptyResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.database.config.JpaConfig;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoutingRuleJpaRepository;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.assets.AssetContents;
import de.bsnsoft.megarepo.repository.assets.AssetRows;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.BlobDeletions;
import de.bsnsoft.megarepo.repository.assets.StorageProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallUploadGate;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A registry with a real database and a real blob store, and a client that pushes and pulls
 * the way Docker and containerd do: layers first, the manifest last, and on a pull everything by
 * digest. What the real ones send can be recorded with {@code test-projects/clients}.
 */
@SpringBootTest(classes = DockerRegistryTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
abstract class DockerRegistryTest {

    static final String MANIFEST = "application/vnd.oci.image.manifest.v1+json";
    static final String INDEX = "application/vnd.oci.image.index.v1+json";
    static final String LAYER = "application/vnd.oci.image.layer.v1.tar+gzip";
    static final Duration GRACE_PERIOD = Duration.ofHours(24);

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("megarepo")
                    .withUsername("megarepo")
                    .withPassword("megarepo")
                    .withUrlParam("stringtype", "unspecified")
                    .waitingFor(Wait.forListeningPort());

    static {
        POSTGRES.start();
        awaitJdbcReady();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");
        registry.add("spring.flyway.placeholder-replacement", () -> "false");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    /** The port forward of a VM-based Docker can lag behind the container's readiness. */
    private static void awaitJdbcReady() {
        long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        while (true) {
            try (var ignored = DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
                return;
            } catch (SQLException e) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("PostgreSQL never became reachable", e);
                }
                try {
                    Thread.sleep(250);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
        }
    }

    @Configuration
    @Import(JpaConfig.class)
    @ImportAutoConfiguration({
        DataSourceAutoConfiguration.class,
        JdbcTemplateAutoConfiguration.class,
        TransactionAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        FlywayAutoConfiguration.class
    })
    static class Config {}

    @TempDir
    Path blobDirectory;

    @TempDir
    Path temporaryDirectory;

    @Autowired AssetJpaRepository assetRepository;
    @Autowired ComponentJpaRepository componentRepository;
    @Autowired RepositoryJpaRepository repositoryRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    final BlobStoreManager blobStores = new BlobStoreManager(new BlobStoreDirectories("data"));
    final DockerProperties properties =
            new DockerProperties(new DockerProperties.Gc(GRACE_PERIOD), new DockerProperties.Proxy(List.of()));

    BlobDeletions blobDeletions;
    AssetStore assetStore;
    DownloadTracker downloads;
    DockerAssets assets;
    DockerUploads uploads;
    DockerProxy proxies;
    DockerRequestHandler registry;
    final RepositoryConfigService repositories = mock(RepositoryConfigService.class);
    final RoutingRuleJpaRepository rules = mock(RoutingRuleJpaRepository.class);
    final RoutingRules routingRules = new RoutingRules(rules, mock(RepositoryJpaRepository.class));
    final RepositoryAccess access = mock(RepositoryAccess.class);
    DockerGarbageCollector garbageCollector;
    RepositoryConfig hosted;

    @BeforeEach
    void startRegistry() {
        jdbc.update("DELETE FROM repository_cleanup_policies");
        jdbc.update("DELETE FROM cleanup_policies");
        jdbc.update("DELETE FROM repositories");
        blobStores.create("default", BlobStoreType.FILE, Map.of("path", blobDirectory.toString()));
        jdbc.update("DELETE FROM blob_deletions");
        blobDeletions = new BlobDeletions(
                jdbc, transactionManager, blobStores, new StorageProperties(Duration.ZERO, false));
        downloads = new DownloadTracker(assetRepository);
        assetStore = new AssetStore(
                blobStores, new AssetContents(blobStores), blobDeletions, new AssetRows(jdbc), assetRepository,
                mock(FirewallUploadGate.class), downloads, transactionManager);
        assets = new DockerAssets(jdbc, assetStore, new DockerCoordinateExtractor());
        uploads = new DockerUploads(properties, new TemporaryFiles(temporaryDirectory));
        when(access.mayUse(any(), any(), any())).thenReturn(true);
        proxies = new DockerProxy(proxyClient(), assets, assetStore, assetRepository, new ProxyCacheChecker());
        registry = new DockerRequestHandler(
                assetRepository, assets, uploads, proxies, assetStore, null, null, null, downloads,
                new DockerGroup(new GroupMemberResolver(repositories), repositories, assetRepository, assetStore,
                        assets, proxies, routingRules, access));
        garbageCollector = new DockerGarbageCollector(
                assets, uploads, repositoryRepository, mock(TaskRunner.class), properties);
        hosted = repository("docker-hosted", RepositoryType.HOSTED, Map.of());
    }

    DockerProxyClient proxyClient() {
        return new DockerProxyClient(
                new RemoteHttpClient(Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo", 0,
                        OutboundProxyProperties.disabled(), new OutboundNetwork()),
                new UpstreamAvailability(Duration.ofSeconds(30), new SimpleMeterRegistry()),
                Duration.ofSeconds(5), "MegaRepo", properties);
    }

    RepositoryConfig repository(String name, RepositoryType type, Map<String, Object> attributes) {
        var entity = new RepositoryEntity();
        entity.setName(name);
        entity.setFormat("docker");
        entity.setType(type.name());
        entity.setBlobStoreName("default");
        entity.setAttributes(attributes);
        entity.setCreatedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());
        UUID id = repositoryRepository.save(entity).getId();
        return new RepositoryConfig(id, name, "docker", type, true, "default", attributes);
    }

    // ---- The client ----

    static byte[] bytes(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    static String digest(byte[] content) {
        return DockerDigest.of(content);
    }

    static Map<String, Object> descriptor(String mediaType, byte[] content) {
        return new LinkedHashMap<>(Map.of(
                "mediaType", mediaType, "digest", digest(content), "size", content.length));
    }

    static Map<String, Object> image(byte[] config, byte[]... layers) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 2);
        manifest.put("mediaType", MANIFEST);
        manifest.put("config", descriptor("application/vnd.oci.image.config.v1+json", config));
        manifest.put("layers", Arrays.stream(layers).map(layer -> descriptor(LAYER, layer)).toList());
        return manifest;
    }

    static Map<String, Object> index(byte[]... manifests) {
        Map<String, Object> index = new LinkedHashMap<>();
        index.put("schemaVersion", 2);
        index.put("mediaType", INDEX);
        index.put("manifests", Arrays.stream(manifests).map(child -> descriptor(MANIFEST, child)).toList());
        return index;
    }

    static byte[] json(Map<String, Object> document) {
        try {
            return JSON.writeValueAsBytes(document);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    FormatResponse request(String method, String path, byte[] body, Map<String, String> headers) {
        return request(method, path, body, headers, Map.of());
    }

    FormatResponse request(
            String method, String path, byte[] body, Map<String, String> headers, Map<String, Object> attributes) {
        String[] parts = path.split("\\?", 2);
        var request = new MockHttpServletRequest(method, "/repository/docker-hosted/" + parts[0]);
        request.setQueryString(parts.length == 2 ? parts[1] : null);
        headers.forEach(request::addHeader);
        attributes.forEach(request::setAttribute);
        if (headers.containsKey("Content-Type")) {
            request.setContentType(headers.get("Content-Type"));
        }
        request.setContent(body);
        return switch (method) {
            case "GET", "HEAD" -> registry.handleHostedGet(hosted, parts[0], request);
            case "DELETE" -> registry.handleHostedDelete(hosted, parts[0], request);
            default -> registry.handleHostedPut(hosted, parts[0], request);
        };
    }

    FormatResponse request(String method, String path) {
        return request(method, path, new byte[0], Map.of());
    }

    static int status(FormatResponse response) {
        return switch (response) {
            case ContentResponse content -> 200;
            case CreatedResponse created -> 201;
            case EmptyResponse empty -> empty.statusCode();
            case ErrorResponseWithHeaders error -> error.statusCode();
            case FormatResponse.NotFoundResponse notFound -> 404;
            default -> throw new AssertionError("unexpected " + response);
        };
    }

    static String errorCode(FormatResponse response) {
        try {
            String body = ((ErrorResponseWithHeaders) response).body();
            return JSON.readTree(body).path("errors").path(0).path("code").asText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] content(FormatResponse response) {
        try (var in = ((ContentResponse) response).content()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @return whether it had to be uploaded, or the registry had it already */
    boolean pushBlob(String image, byte[] blob) {
        if (status(request("HEAD", "v2/" + image + "/blobs/" + digest(blob))) == 200) {
            return false;
        }
        assertThat(status(request("POST", "v2/" + image + "/blobs/uploads/?digest=" + digest(blob), blob, Map.of())))
                .isEqualTo(201);
        return true;
    }

    FormatResponse pushManifest(String image, String reference, Map<String, Object> manifest) {
        return request("PUT", "v2/" + image + "/manifests/" + reference, json(manifest),
                Map.of("Content-Type", manifest.get("mediaType").toString()));
    }

    /** Pushes an image with a config and layers made from the given names. */
    Map<String, Object> pushImage(String image, String reference, String config, String... layers) {
        byte[][] contents = Arrays.stream(layers).map(DockerRegistryTest::bytes).toArray(byte[][]::new);
        pushBlob(image, bytes(config));
        for (byte[] layer : contents) {
            pushBlob(image, layer);
        }
        Map<String, Object> manifest = image(bytes(config), contents);
        String target = reference == null ? digest(json(manifest)) : reference;
        assertThat(status(pushManifest(image, target, manifest))).isEqualTo(201);
        return manifest;
    }

    /** @return what is missing, empty if the image is complete */
    @SuppressWarnings("unchecked")
    List<String> pull(String image, String reference) {
        FormatResponse head = request("HEAD", "v2/" + image + "/manifests/" + reference);
        if (!(head instanceof ContentResponse found)) {
            return List.of(reference);
        }
        String digest = found.headers().get("Docker-Content-Digest");
        FormatResponse answer = request("GET", "v2/" + image + "/manifests/" + digest);
        if (!(answer instanceof ContentResponse)) {
            return List.of(digest);
        }
        byte[] manifest = content(answer);
        assertThat(digest(manifest)).isEqualTo(digest);

        List<String> missing = new ArrayList<>();
        try {
            Map<String, Object> document = JSON.readValue(manifest, Map.class);
            for (var child : (List<Map<String, Object>>) document.getOrDefault("manifests", List.of())) {
                missing.addAll(pull(image, child.get("digest").toString()));
            }
            var blobs = new ArrayList<>((List<Map<String, Object>>) document.getOrDefault("layers", List.of()));
            if (document.containsKey("config")) {
                blobs.add((Map<String, Object>) document.get("config"));
            }
            for (var blob : blobs) {
                String blobDigest = blob.get("digest").toString();
                FormatResponse layer = request("GET", "v2/" + image + "/blobs/" + blobDigest);
                if (!(layer instanceof ContentResponse)) {
                    missing.add(blobDigest);
                } else {
                    assertThat(digest(content(layer))).isEqualTo(blobDigest);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return missing;
    }

    // ---- A look behind the scenes ----

    /** Makes everything in the registry look as if it had been pushed that long ago. */
    void age(Duration age) {
        var then = Timestamp.from(Instant.now().minus(age));
        jdbc.update("UPDATE assets SET created_at = ?, updated_at = ?, last_modified = ?", then, then, then);
    }

    List<String> paths() {
        return jdbc.queryForList("SELECT path FROM assets ORDER BY path", String.class);
    }

    AssetEntity asset(String path) {
        return assetRepository.findByRepositoryIdAndPath(hosted.id(), path).orElseThrow();
    }

    void removeContent(String path) {
        blobStores.get("default").delete(BlobRef.parse(asset(path).getBlobRef()));
    }

    /** No row without content, and no content without a row. */
    void assertConsistent() {
        blobDeletions.purge();
        var used = jdbc.queryForList("SELECT DISTINCT blob_ref FROM assets", String.class).stream()
                .map(ref -> BlobRef.parse(ref).blobId())
                .collect(Collectors.toSet());
        Path content = blobDirectory.resolve("content");
        try (var files = Files.walk(content)) {
            var stored = files.filter(file -> file.toString().endsWith(".bytes"))
                    .map(file -> content.relativize(file).toString().replace(".bytes", ""))
                    .collect(Collectors.toSet());
            assertThat(stored).isEqualTo(used);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
