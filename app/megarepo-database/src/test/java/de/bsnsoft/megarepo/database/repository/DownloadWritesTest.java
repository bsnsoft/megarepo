package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What a download writes: the day it happened, and an audit entry. */
@SpringBootTest
class DownloadWritesTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        var jdbcUrl = PostgresTestSupport.freshDatabase("download_writes");
        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.datasource.username", () -> PostgresTestSupport.USERNAME);
        registry.add("spring.datasource.password", () -> PostgresTestSupport.PASSWORD);
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");
        registry.add("spring.flyway.placeholder-replacement", () -> "false");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired private AssetJpaRepository assets;
    @Autowired private AuditLogJpaRepository auditLog;
    @Autowired private AuditLogBatchWriter auditLogBatchWriter;
    @Autowired private JdbcTemplate jdbcTemplate;

    private UUID repositoryId;

    @BeforeEach
    void repository() {
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM repositories");
        repositoryId = jdbcTemplate.queryForObject("""
                INSERT INTO repositories (name, format, type, blob_store_name)
                VALUES ('r', 'raw', 'HOSTED', 'default') RETURNING id""", UUID.class);
    }

    @Test
    @DisplayName("a download leaves an upload alone that happened since it read the asset")
    void onlyTheDateIsWritten() {
        var asset = asset("a", null);
        jdbcTemplate.update("UPDATE assets SET blob_ref = 'default@new', size = 2 WHERE id = ?", asset);

        assertThat(assets.markDownloaded(List.of(asset))).isEqualTo(1);

        var stored = assets.findById(asset).orElseThrow();
        assertThat(stored.getBlobRef()).isEqualTo("default@new");
        assertThat(stored.getSize()).isEqualTo(2);
        assertThat(stored.getLastDownloaded()).isBetween(Instant.now().minusSeconds(60), Instant.now().plusSeconds(60));
    }

    @Test
    @DisplayName("once a day for each asset")
    void onceADay() {
        var never = asset("never", null);
        var recently = asset("recently", Instant.now().minus(23, ChronoUnit.HOURS));
        var yesterday = asset("yesterday", Instant.now().minus(25, ChronoUnit.HOURS));
        var all = List.of(never, recently, yesterday, never);

        assertThat(assets.markDownloaded(all)).isEqualTo(2);
        assertThat(assets.markDownloaded(all)).isZero();
    }

    @Test
    @DisplayName("a date from a clock that was ahead is corrected")
    void dateFromTheFuture() {
        var asset = asset("a", Instant.now().plus(40, ChronoUnit.DAYS));

        assertThat(assets.markDownloaded(List.of(asset))).isEqualTo(1);

        assertThat(assets.findById(asset).orElseThrow().getLastDownloaded()).isBefore(Instant.now().plusSeconds(60));
    }

    @Test
    @DisplayName("does not wait for an upload that holds the row")
    void lockedRowsAreSkipped() throws Exception {
        var locked = asset("locked", null);
        var free = asset("free", null);
        try (var upload = jdbcTemplate.getDataSource().getConnection()) {
            upload.setAutoCommit(false);
            upload.createStatement().execute("UPDATE assets SET size = 5 WHERE path = 'locked'");

            assertThat(assets.markDownloaded(List.of(locked, free))).isEqualTo(1);

            upload.rollback();
            upload.setAutoCommit(true);
        }
        assertThat(assets.markDownloaded(List.of(locked, free))).isEqualTo(1);
    }

    @Test
    @DisplayName("audit entries are stored as given, all or none")
    void auditBatch() {
        var full = auditEntry("DOWNLOAD", "a/b.jar");
        full.setUserId("alice");
        full.setSourceUrl("https://upstream/a/b.jar");
        full.setSize(42L);
        full.setIpAddress("10.0.0.1");
        full.setFormat("raw");
        full.setDurationMs(7L);
        var sparse = auditEntry("DELETE", null);

        auditLogBatchWriter.insert(List.of(full, sparse));

        assertThat(auditLog.findAll()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("id")
                .containsExactlyInAnyOrder(full, sparse);
        assertThatThrownBy(() -> auditLogBatchWriter.insert(
                        List.of(auditEntry("UPLOAD", "good"), auditEntry("an action that is too long", "bad"))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(auditLog.count()).isEqualTo(2);
    }

    private static AuditLogEntity auditEntry(String action, String path) {
        var entry = new AuditLogEntity();
        // PostgreSQL keeps microseconds, and Instant.now() is finer on Linux.
        entry.setTimestamp(Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MICROS));
        entry.setAction(action);
        entry.setRepository("r");
        entry.setPath(path);
        return entry;
    }

    private UUID asset(String path, Instant lastDownloaded) {
        var asset = new AssetEntity();
        asset.setRepositoryId(repositoryId);
        asset.setFormat("raw");
        asset.setPath(path);
        asset.setBlobRef("default@old");
        asset.setSize(1L);
        asset.setLastDownloaded(lastDownloaded);
        asset.setLastModified(Instant.now());
        asset.setCreatedAt(Instant.now());
        asset.setUpdatedAt(Instant.now());
        return assets.save(asset).getId();
    }
}
