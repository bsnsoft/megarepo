package de.bsnsoft.megarepo.repository;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration of the audit log, under {@code megarepo.audit}.
 *
 * @param retentionDays how long entries are kept. 0 keeps them forever, and so does a
 *     negative value: read literally it would delete everything.
 * @param queueCapacity how many entries may wait to be written before requests write
 *     theirs themselves
 */
@ConfigurationProperties(prefix = "megarepo.audit")
public record AuditProperties(
        @DefaultValue("180") int retentionDays,
        @DefaultValue("10000") int queueCapacity) {

    public boolean keepsForever() {
        return retentionDays <= 0;
    }
}
