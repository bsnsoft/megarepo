package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ComponentJpaRepository#findOrCreate} against the migrated schema. Not
 * {@code @Transactional}: the point is what independent transactions see of each
 * other.
 */
@SpringBootTest
class ComponentFindOrCreateTest {

    private static final int CLIENTS = 20;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> PostgresTestSupport.freshDatabase("find_or_create"));
        registry.add("spring.datasource.username", () -> PostgresTestSupport.USERNAME);
        registry.add("spring.datasource.password", () -> PostgresTestSupport.PASSWORD);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> CLIENTS);
        registry.add("spring.flyway.placeholder-replacement", () -> "false");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private ComponentJpaRepository components;
    @Autowired private RepositoryJpaRepository repositories;

    private UUID repositoryId;

    @BeforeEach
    void createRepository() {
        var repository = new RepositoryEntity();
        repository.setName("proxy-" + UUID.randomUUID());
        repository.setFormat("pypi");
        repository.setType("PROXY");
        repository.setOnline(true);
        repository.setBlobStoreName("default");
        repository.setAttributes(Map.of());
        repository.setCreatedAt(Instant.now());
        repository.setUpdatedAt(Instant.now());
        repositoryId = repositories.save(repository).getId();
    }

    @ParameterizedTest(name = "namespace {0}")
    @NullSource
    @ValueSource(strings = "com.example")
    @DisplayName("concurrent callers all get the one row, with and without a namespace")
    void concurrentCallersShareOneRow(String namespace) throws Exception {
        var startTogether = new CyclicBarrier(CLIENTS);
        ExecutorService pool = Executors.newFixedThreadPool(CLIENTS);
        try {
            for (int round = 0; round < 10; round++) {
                String version = "1.0." + round;
                List<Future<UUID>> results = new ArrayList<>();
                for (int client = 0; client < CLIENTS; client++) {
                    results.add(pool.submit(() -> {
                        startTogether.await(10, TimeUnit.SECONDS);
                        return components
                                .findOrCreate(repositoryId, "pypi", namespace, "numpy", version)
                                .getId();
                    }));
                }
                Set<UUID> ids = new HashSet<>();
                for (Future<UUID> result : results) {
                    ids.add(result.get(30, TimeUnit.SECONDS));
                }
                assertThat(ids).as("round %d", round).hasSize(1);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(components.countByRepositoryId(repositoryId)).isEqualTo(10);
    }

    @Test
    @DisplayName("a created component carries its coordinates and usable defaults")
    void createdComponentIsComplete() {
        ComponentEntity created = components.findOrCreate(repositoryId, "npm", "@scope", "lib", "1.2.3");

        assertThat(created.getRepositoryId()).isEqualTo(repositoryId);
        assertThat(created.getFormat()).isEqualTo("npm");
        assertThat(created.getNamespace()).isEqualTo("@scope");
        assertThat(created.getName()).isEqualTo("lib");
        assertThat(created.getVersion()).isEqualTo("1.2.3");
        assertThat(created.getAttributes()).isEmpty();
        assertThat(created.getCreatedAt()).isNotNull();
        assertThat(created.getUpdatedAt()).isNotNull();
    }
}
