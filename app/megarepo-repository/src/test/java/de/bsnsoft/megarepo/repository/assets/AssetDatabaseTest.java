package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.config.JpaConfig;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.firewall.FirewallUploadGate;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The migrated schema in a real PostgreSQL, and a blob store in a real directory. */
@SpringBootTest(classes = AssetDatabaseTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
abstract class AssetDatabaseTest {

    static final Duration GRACE_PERIOD = Duration.ofHours(24);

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

    @Autowired AssetJpaRepository assets;
    @Autowired RepositoryJpaRepository repositories;
    @Autowired InstanceSecretJpaRepository instanceSecrets;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    final BlobStoreManager blobStores = new BlobStoreManager(new BlobStoreDirectories("data"));
    final FirewallUploadGate firewall = mock(FirewallUploadGate.class);

    BlobDeletions deletions;
    AssetStore store;
    RepositoryConfig repo;

    @BeforeEach
    void startWithNothing() {
        jdbc.update("DELETE FROM repositories");
        jdbc.update("DELETE FROM blob_deletions");
        jdbc.update("DELETE FROM blob_store_checks");
        jdbc.update("DELETE FROM blob_stores WHERE name <> 'default'");
        jdbc.update("DELETE FROM instance_secrets");
        blobStores.create("default", BlobStoreType.FILE, Map.of("path", blobDirectory.toString()));
        deletions = deletions(GRACE_PERIOD);
        store = new AssetStore(
                blobStores, new AssetContents(blobStores), deletions, new AssetRows(jdbc), assets, firewall,
                new DownloadTracker(assets), transactionManager);
        repo = repository("files", RepositoryType.HOSTED, "ALLOW");
    }

    BlobDeletions deletions(Duration gracePeriod) {
        return new BlobDeletions(jdbc, transactionManager, blobStores, new StorageProperties(gracePeriod, false));
    }

    RepositoryConfig repository(String name, RepositoryType type, String writePolicy) {
        Map<String, Object> attributes = Map.of("storage", Map.of("writePolicy", writePolicy));
        var entity = new RepositoryEntity();
        entity.setName(name);
        entity.setFormat("raw");
        entity.setType(type.name());
        entity.setBlobStoreName("default");
        entity.setAttributes(attributes);
        entity.setCreatedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());
        UUID id = repositories.save(entity).getId();
        return new RepositoryConfig(id, name, "raw", type, true, "default", attributes);
    }

    AssetUpload upload(String path, String content) {
        return upload(path, BlobContent.of(content.getBytes(StandardCharsets.UTF_8)));
    }

    AssetUpload upload(String path, BlobContent content) {
        return new AssetUpload(repo, "alice", "10.0.0.1")
                .component(new ComponentCoordinates("group", path, "1", Map.of()))
                .file(path, "text/plain", content);
    }

    AssetEntity asset(String path) {
        return assets.findByRepositoryIdAndPath(repo.id(), path).orElseThrow();
    }

    String contentOf(String path) {
        try (Blob blob = store.open(asset(path)).orElseThrow()) {
            return new String(blob.inputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<String> marked() {
        return jdbc.queryForList("SELECT blob_ref FROM blob_deletions ORDER BY 1", String.class);
    }

    /** The blobs on the disk, as {@code assets.blob_ref}. */
    Set<String> storedBlobs() {
        return files(".bytes").stream()
                .map(name -> "default@" + name.substring(0, name.length() - ".bytes".length()))
                .collect(Collectors.toSet());
    }

    Set<String> files(String suffix) {
        Path content = blobDirectory.resolve("content");
        try (Stream<Path> files = Files.walk(content)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> content.relativize(file).toString())
                    .filter(name -> name.endsWith(suffix))
                    .collect(Collectors.toSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** No asset without content, and once everything that is marked has been deleted, no content without an asset. */
    void assertConsistent() {
        var used = Set.copyOf(jdbc.queryForList(
                "SELECT blob_ref FROM assets WHERE blob_ref IS NOT NULL", String.class));
        assertThat(storedBlobs()).containsAll(used);
        deletions(Duration.ZERO).purge();
        assertThat(storedBlobs()).isEqualTo(used);
        assertThat(files(".tmp")).isEmpty();
        assertThat(files(".properties")).hasSameSizeAs(used);
    }
}
