package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import de.bsnsoft.megarepo.database.repository.AuditLogBatchWriter;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Writes and reads the audit log.
 *
 * <p>Entries are written in the background, so that a download does not wait for its audit
 * entry. They show up a moment after the request, with the time of the request. If more
 * come in than the database takes, requests write their entries themselves; see
 * {@link WriteBehindQueue}.
 */
@Service
@EnableConfigurationProperties(AuditProperties.class)
public class AuditService {

    private final AuditLogJpaRepository auditLogJpaRepository;
    private final WriteBehindQueue<AuditLogEntity> queue;

    public AuditService(
            AuditLogJpaRepository auditLogJpaRepository,
            AuditLogBatchWriter batchWriter,
            AuditProperties properties) {
        this.auditLogJpaRepository = auditLogJpaRepository;
        this.queue = new WriteBehindQueue<>("audit-log", properties.queueCapacity(), batchWriter::insert);
    }

    /** By now the web server has answered its last request, so nothing is added any more. */
    @PreDestroy
    void close() {
        queue.close();
    }

    public void logDownload(
            String user, String repo, String path, String format, long size, String ip, long durationMs) {
        add("DOWNLOAD", user, repo, path, null, format, size, ip, durationMs);
    }

    public void logUpload(String user, String repo, String path, String format, long size, String ip) {
        add("UPLOAD", user, repo, path, null, format, size, ip, null);
    }

    public void logDelete(String user, String repo, String path, String format, String ip) {
        add("DELETE", user, repo, path, null, format, null, ip, null);
    }

    public void logProxyFetch(
            String user,
            String repo,
            String path,
            String sourceUrl,
            String format,
            long size,
            String ip,
            long durationMs) {
        add("PROXY_FETCH", user, repo, path, sourceUrl, format, size, ip, durationMs);
    }

    public void logCacheHit(String user, String repo, String path, String format, String ip) {
        add("CACHE_HIT", user, repo, path, null, format, null, ip, null);
    }

    public Page<AuditLogEntity> findByRepository(String repository, Pageable pageable) {
        return auditLogJpaRepository.findByRepositoryOrderByTimestampDesc(repository, pageable);
    }

    public Page<AuditLogEntity> findByUser(String userId, Pageable pageable) {
        return auditLogJpaRepository.findByUserIdOrderByTimestampDesc(userId, pageable);
    }

    public Page<AuditLogEntity> findByTimeRange(Instant from, Instant to, Pageable pageable) {
        return auditLogJpaRepository.findByTimestampBetween(from, to, pageable);
    }

    public Page<AuditLogEntity> findByRepositoryAndTimeRange(
            String repository, Instant from, Instant to, Pageable pageable) {
        return auditLogJpaRepository.findByRepositoryAndTimestampBetween(repository, from, to, pageable);
    }

    public Page<AuditLogEntity> findByAction(String action, Pageable pageable) {
        return auditLogJpaRepository.findByAction(action, pageable);
    }

    public Page<AuditLogEntity> findByRepositoryAndAction(String repository, String action, Pageable pageable) {
        return auditLogJpaRepository.findByRepositoryAndAction(repository, action, pageable);
    }

    public Page<AuditLogEntity> findAll(Pageable pageable) {
        return auditLogJpaRepository.findAll(pageable);
    }

    private void add(
            String action,
            String user,
            String repo,
            String path,
            String sourceUrl,
            String format,
            Long size,
            String ip,
            Long durationMs) {
        var entry = new AuditLogEntity();
        entry.setTimestamp(Instant.now());
        entry.setUserId(limit(user, 200));
        entry.setAction(action);
        entry.setRepository(repo);
        entry.setPath(limit(path, 2048));
        entry.setSourceUrl(limit(sourceUrl, 2048));
        entry.setFormat(format);
        entry.setSize(size);
        entry.setIpAddress(limit(ip, 45));
        entry.setDurationMs(durationMs);
        queue.add(entry);
    }

    /**
     * Cuts what the client controls to the width of its column. The address, for one, comes
     * from a header: refusing an entry because of it would let anybody stay out of the log.
     */
    private static String limit(String value, int length) {
        return value == null || value.length() <= length ? value : value.substring(0, length);
    }
}
