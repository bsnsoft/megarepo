package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import de.bsnsoft.megarepo.database.repository.AuditLogBatchWriter;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    /**
     * A client has asked with HEAD whether a file is there, or has changed. No content was sent, so
     * this is not a download. It needs the same permission as one, though, which is why {@code
     * RepositoryPermissionPreview} has to know about it.
     */
    public void logHead(String user, String repo, String path, String format, String ip, long durationMs) {
        add("HEAD", user, repo, path, null, format, null, ip, durationMs);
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

    /**
     * What to look for in the audit log. All conditions have to be met; {@code null} is no condition.
     *
     * @param path part of the path, whatever the case
     * @param from the first moment
     * @param to   the first moment that is not included any more
     */
    public record Filter(String repository, String user, String action, String path, Instant from, Instant to) {

        public static final Filter ALL = new Filter(null, null, null, null, null, null);
    }

    public Page<AuditLogEntity> find(Filter filter, Pageable pageable) {
        return auditLogJpaRepository.findAll(
                (entry, query, criteria) -> {
                    List<Predicate> conditions = new ArrayList<>();
                    addEqual(conditions, criteria, entry.get("repository"), filter.repository());
                    addEqual(conditions, criteria, entry.get("userId"), filter.user());
                    addEqual(conditions, criteria, entry.get("action"), filter.action());
                    if (filter.path() != null && !filter.path().isBlank()) {
                        conditions.add(criteria.greaterThan(
                                criteria.locate(criteria.lower(entry.get("path")), filter.path().strip().toLowerCase(Locale.ROOT)),
                                0));
                    }
                    if (filter.from() != null) {
                        conditions.add(criteria.greaterThanOrEqualTo(entry.get("timestamp"), filter.from()));
                    }
                    if (filter.to() != null) {
                        conditions.add(criteria.lessThan(entry.get("timestamp"), filter.to()));
                    }
                    return criteria.and(conditions.toArray(new Predicate[0]));
                },
                pageable);
    }

    private static void addEqual(
            List<Predicate> conditions, CriteriaBuilder criteria, Expression<?> field, String value) {
        if (value != null && !value.isBlank()) {
            conditions.add(criteria.equal(field, value.strip()));
        }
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
