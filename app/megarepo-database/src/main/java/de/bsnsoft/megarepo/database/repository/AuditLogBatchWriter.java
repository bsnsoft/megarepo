package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Inserts many audit entries in one round trip. Hibernate cannot do that here: with ids
 * assigned by the database it sends one INSERT after the other.
 */
@Repository
public class AuditLogBatchWriter {

    private final JdbcTemplate jdbcTemplate;

    public AuditLogBatchWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Stores all entries or, if one of them is refused, none. */
    @Transactional
    public void insert(List<AuditLogEntity> entries) {
        jdbcTemplate.batchUpdate("""
                INSERT INTO audit_log (timestamp, user_id, action, repository, path, source_url,
                    size, ip_address, format, duration_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, entries, entries.size(), (statement, entry) -> {
            statement.setObject(1, entry.getTimestamp().atOffset(ZoneOffset.UTC));
            statement.setString(2, entry.getUserId());
            statement.setString(3, entry.getAction());
            statement.setString(4, entry.getRepository());
            statement.setString(5, entry.getPath());
            statement.setString(6, entry.getSourceUrl());
            statement.setObject(7, entry.getSize(), Types.BIGINT);
            statement.setString(8, entry.getIpAddress());
            statement.setString(9, entry.getFormat());
            statement.setObject(10, entry.getDurationMs(), Types.BIGINT);
        });
    }
}
