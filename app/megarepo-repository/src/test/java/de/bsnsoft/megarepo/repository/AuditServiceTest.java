package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import de.bsnsoft.megarepo.database.repository.AuditLogBatchWriter;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AuditServiceTest {

    @Mock
    private AuditLogJpaRepository auditLogJpaRepository;

    @Mock
    private AuditLogBatchWriter batchWriter;

    @Captor
    private ArgumentCaptor<List<AuditLogEntity>> written;

    private AuditService auditService;

    @BeforeEach
    void setUp() {
        auditService = new AuditService(auditLogJpaRepository, batchWriter, new AuditProperties(180, 100));
    }

    @Test
    void logDownload_createsCorrectEntity() {
        auditService.logDownload("admin", "maven-releases", "com/example/lib-1.0.jar", "maven2", 1024L, "192.168.1.1", 50L);

        AuditLogEntity saved = written();
        assertNotNull(saved.getTimestamp());
        assertEquals("admin", saved.getUserId());
        assertEquals("DOWNLOAD", saved.getAction());
        assertEquals("maven-releases", saved.getRepository());
        assertEquals("com/example/lib-1.0.jar", saved.getPath());
        assertEquals("maven2", saved.getFormat());
        assertEquals(1024L, saved.getSize());
        assertEquals("192.168.1.1", saved.getIpAddress());
        assertEquals(50L, saved.getDurationMs());
        assertNull(saved.getSourceUrl());
    }

    @Test
    void logUpload_createsCorrectEntity() {
        auditService.logUpload("deployer", "maven-releases", "com/example/lib-2.0.jar", "maven2", 2048L, "10.0.0.5");

        AuditLogEntity saved = written();
        assertNotNull(saved.getTimestamp());
        assertEquals("deployer", saved.getUserId());
        assertEquals("UPLOAD", saved.getAction());
        assertEquals("maven-releases", saved.getRepository());
        assertEquals("com/example/lib-2.0.jar", saved.getPath());
        assertEquals("maven2", saved.getFormat());
        assertEquals(2048L, saved.getSize());
        assertEquals("10.0.0.5", saved.getIpAddress());
        assertNull(saved.getDurationMs());
        assertNull(saved.getSourceUrl());
    }

    @Test
    void logDelete_createsCorrectEntity() {
        auditService.logDelete("admin", "maven-releases", "com/example/old-1.0.jar", "maven2", "192.168.1.1");

        AuditLogEntity saved = written();
        assertNotNull(saved.getTimestamp());
        assertEquals("admin", saved.getUserId());
        assertEquals("DELETE", saved.getAction());
        assertEquals("maven-releases", saved.getRepository());
        assertEquals("com/example/old-1.0.jar", saved.getPath());
        assertEquals("maven2", saved.getFormat());
        assertNull(saved.getSize());
        assertEquals("192.168.1.1", saved.getIpAddress());
        assertNull(saved.getDurationMs());
    }

    @Test
    void logProxyFetch_createsCorrectEntity() {
        auditService.logProxyFetch(
                "anonymous",
                "maven-central",
                "org/apache/commons/commons-lang3/3.12.0/commons-lang3-3.12.0.jar",
                "https://repo1.maven.org/maven2/org/apache/commons/commons-lang3/3.12.0/commons-lang3-3.12.0.jar",
                "maven2",
                512000L,
                "172.16.0.1",
                320L);

        AuditLogEntity saved = written();
        assertNotNull(saved.getTimestamp());
        assertEquals("anonymous", saved.getUserId());
        assertEquals("PROXY_FETCH", saved.getAction());
        assertEquals("maven-central", saved.getRepository());
        assertEquals("org/apache/commons/commons-lang3/3.12.0/commons-lang3-3.12.0.jar", saved.getPath());
        assertEquals(
                "https://repo1.maven.org/maven2/org/apache/commons/commons-lang3/3.12.0/commons-lang3-3.12.0.jar",
                saved.getSourceUrl());
        assertEquals("maven2", saved.getFormat());
        assertEquals(512000L, saved.getSize());
        assertEquals("172.16.0.1", saved.getIpAddress());
        assertEquals(320L, saved.getDurationMs());
    }

    @Test
    void logCacheHit_createsCorrectEntity() {
        auditService.logCacheHit("admin", "maven-central", "org/example/lib-1.0.pom", "maven2", "10.0.0.1");

        AuditLogEntity saved = written();
        assertNotNull(saved.getTimestamp());
        assertEquals("admin", saved.getUserId());
        assertEquals("CACHE_HIT", saved.getAction());
        assertEquals("maven-central", saved.getRepository());
        assertEquals("org/example/lib-1.0.pom", saved.getPath());
        assertEquals("maven2", saved.getFormat());
        assertNull(saved.getSize());
        assertEquals("10.0.0.1", saved.getIpAddress());
        assertNull(saved.getDurationMs());
        assertNull(saved.getSourceUrl());
    }

    /** The address comes from X-Forwarded-For. A long one used to keep the entry out of the log. */
    @Test
    void valuesThatAreTooLongAreCut() {
        auditService.logDownload("u".repeat(300), "raw", "p".repeat(3000), "raw", 1L, "1".repeat(100), 1L);

        AuditLogEntity saved = written();
        assertEquals(200, saved.getUserId().length());
        assertEquals(2048, saved.getPath().length());
        assertEquals(45, saved.getIpAddress().length());
    }

    /** The one entry written; closing the service writes what is waiting. */
    private AuditLogEntity written() {
        auditService.close();
        verify(batchWriter).insert(written.capture());
        assertEquals(1, written.getValue().size());
        return written.getValue().getFirst();
    }
}
