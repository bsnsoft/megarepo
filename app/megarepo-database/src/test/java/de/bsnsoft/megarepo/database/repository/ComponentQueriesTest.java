package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Questions about all components of a repository that are answered without loading all of them. */
@SpringBootTest
class ComponentQueriesTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        var jdbcUrl = PostgresTestSupport.freshDatabase("component_queries");
        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.datasource.username", () -> PostgresTestSupport.USERNAME);
        registry.add("spring.datasource.password", () -> PostgresTestSupport.PASSWORD);
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");
        registry.add("spring.flyway.placeholder-replacement", () -> "false");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private ComponentJpaRepository components;
    @Autowired private AssetJpaRepository assets;
    @Autowired private JdbcTemplate jdbcTemplate;

    private UUID repository;
    private UUID other;

    @BeforeEach
    void repositories() {
        jdbcTemplate.update("DELETE FROM repositories");
        repository = repository("r");
        other = repository("other");
    }

    @Test
    @DisplayName("surplus versions: all but the newest of each component, by the time of their creation")
    void surplusVersions() {
        var oldest = component(repository, "com.acme", "lib", "3.0", 1);
        component(repository, "com.acme", "lib", "1.0", 3);
        component(repository, "com.acme", "lib", "2.0", 2);
        component(repository, "org.other", "lib", "1.0", 1);
        var oldestWithoutNamespace = component(repository, null, "lib", "1.0", 1);
        component(repository, null, "lib", "1.1", 2);
        component(repository, null, "lib", "1.2", 3);
        component(other, "com.acme", "lib", "9.0", 9);

        assertThat(components.findSurplusVersions(repository, 2))
                .containsExactlyInAnyOrder(oldest, oldestWithoutNamespace);
        assertThat(components.findSurplusVersions(repository, 3)).isEmpty();
        assertThat(components.findSurplusVersions(repository, 0)).hasSize(7);
    }

    @Test
    @DisplayName("names: each once, in order, and only of this repository")
    void names() {
        component(repository, null, "b", "1.0", 1);
        component(repository, null, "a", "1.0", 1);
        component(repository, null, "a", "2.0-beta", 1);
        component(other, null, "c", "1.0", 1);

        assertThat(components.findNames(repository)).containsExactly("a", "b");
        assertThat(components.findNames(repository, "BETA")).containsExactly("a");
        assertThat(components.findByRepositoryIdAndNameIn(repository, List.of("a", "c")))
                .extracting(ComponentEntity::getVersion).containsExactlyInAnyOrder("1.0", "2.0-beta");
    }

    @Test
    @DisplayName("the files of a Python package, however its name was spelled")
    void spellings() {
        file(component(repository, null, "My_Package", "1.0", 1), "packages/My_Package-1.0.tar.gz");
        file(component(repository, null, "my.package", "2.0", 1), "packages/my.package-2.0.tar.gz");
        file(component(repository, null, "mypackage", "1.0", 1), "packages/mypackage-1.0.tar.gz");
        file(component(repository, null, "my-package-extras", "1.0", 1), "packages/my-package-extras-1.0.tar.gz");
        file(component(other, null, "my-package", "3.0", 1), "packages/my-package-3.0.tar.gz");

        var names = components.findNamesLike(repository, "^my[-_.]+package$");

        assertThat(names).containsExactlyInAnyOrder("My_Package", "my.package");
        assertThat(assets.findByComponentNames(repository, names)).extracting(AssetEntity::getPath)
                .containsExactlyInAnyOrder("packages/My_Package-1.0.tar.gz", "packages/my.package-2.0.tar.gz");
    }

    @Test
    @DisplayName("page by page, each component once, even if some are deleted on the way")
    void everyComponentOnce() {
        for (int i = 0; i < 25; i++) {
            component(repository, null, "c" + i, "1.0", 1);
        }
        component(other, null, "c", "1.0", 1);
        var names = new ArrayList<String>();
        var last = new UUID(0, 0);
        for (var page = components.findNext(List.of(repository), last, Limit.of(10)); !page.isEmpty();
                page = components.findNext(List.of(repository), last, Limit.of(10))) {
            page.forEach(component -> names.add(component.getName()));
            last = page.getLast().getId();
            jdbcTemplate.update("DELETE FROM components WHERE id = ?", last);
        }

        assertThat(names).hasSize(25).doesNotHaveDuplicates();
        assertThat(components.findNext(new UUID(0, 0), Limit.of(100))).hasSize(25 - 3 + 1);
    }

    private UUID repository(String name) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO repositories (name, format, type, blob_store_name)
                VALUES (?, 'raw', 'HOSTED', 'default') RETURNING id""", UUID.class, name);
    }

    private UUID component(UUID repositoryId, String namespace, String name, String version, int createdOnDay) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO components (repository_id, format, namespace, name, version, created_at)
                VALUES (?, 'raw', ?, ?, ?, DATE '2026-01-01' + ?) RETURNING id""",
                UUID.class, repositoryId, namespace, name, version, createdOnDay);
    }

    private void file(UUID component, String path) {
        jdbcTemplate.update("""
                INSERT INTO assets (repository_id, component_id, format, path)
                SELECT repository_id, id, format, ? FROM components WHERE id = ?""", path, component);
    }
}
