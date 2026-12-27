package de.bsnsoft.megarepo.tasks.purge;

import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.repository.AuditProperties;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CancellationException;

/**
 * Deletes audit log entries that are older than {@code megarepo.audit.retention-days}.
 *
 * <p>In batches, each committed on its own: after an upgrade there may be years of entries to
 * delete, and one transaction for all of them would be long, and lost if it is interrupted.
 */
@Component
public class AuditLogPurgeTask {

    /** Task type in {@code scheduled_tasks.type}; must match V24. */
    public static final String TASK_TYPE = "audit.purge";

    static final int BATCH_SIZE = 5_000;

    private static final Logger log = LoggerFactory.getLogger(AuditLogPurgeTask.class);

    private final AuditLogJpaRepository auditLogRepository;
    private final AuditProperties properties;
    private final TaskRunner taskRunner;

    public AuditLogPurgeTask(
            AuditLogJpaRepository auditLogRepository, AuditProperties properties, TaskRunner taskRunner) {
        this.auditLogRepository = auditLogRepository;
        this.properties = properties;
        this.taskRunner = taskRunner;
    }

    @PostConstruct
    void register() {
        taskRunner.registerHandler(TASK_TYPE, this::execute);
    }

    public void execute() {
        if (properties.keepsForever()) {
            log.info("Audit log entries are kept forever (megarepo.audit.retention-days={}), nothing to purge",
                    properties.retentionDays());
            return;
        }
        var cutoff = Instant.now().minus(Duration.ofDays(properties.retentionDays()));
        long total = 0;
        int deleted;
        do {
            if (Thread.interrupted()) {
                throw new CancellationException("Audit log purge was interrupted");
            }
            deleted = auditLogRepository.deleteOldest(cutoff, BATCH_SIZE);
            total += deleted;
        } while (deleted > 0);

        log.info("Audit log purge complete: deleted {} entries older than {} days", total, properties.retentionDays());
    }
}
