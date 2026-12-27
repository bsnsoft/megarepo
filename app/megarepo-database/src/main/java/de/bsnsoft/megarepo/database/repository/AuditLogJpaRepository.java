package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface AuditLogJpaRepository extends JpaRepository<AuditLogEntity, Long> {

    Page<AuditLogEntity> findByRepositoryOrderByTimestampDesc(String repository, Pageable pageable);

    Page<AuditLogEntity> findByUserIdOrderByTimestampDesc(String userId, Pageable pageable);

    Page<AuditLogEntity> findByTimestampBetween(Instant from, Instant to, Pageable pageable);

    Page<AuditLogEntity> findByRepositoryAndTimestampBetween(
            String repository, Instant from, Instant to, Pageable pageable);

    Page<AuditLogEntity> findByAction(String action, Pageable pageable);

    Page<AuditLogEntity> findByRepositoryAndAction(String repository, String action, Pageable pageable);

    long countByActionAndTimestampAfter(String action, Instant after);

    @Query("SELECT COALESCE(SUM(a.size), 0) FROM AuditLogEntity a WHERE a.action = :action AND a.timestamp > :after")
    long sumSizeByActionAndTimestampAfter(@Param("action") String action, @Param("after") Instant after);

    List<AuditLogEntity> findTop50ByOrderByTimestampDesc();

    @Query("SELECT COUNT(DISTINCT a.userId) FROM AuditLogEntity a "
            + "WHERE a.timestamp > :since "
            + "AND a.userId IS NOT NULL AND a.userId <> 'anonymous'")
    int countDistinctActiveUsers(@Param("since") Instant since);

    /** What somebody did in a repository, how often and when last. */
    interface AccountActivity {
        String getUserId();

        String getAction();

        String getRepository();

        long getRequests();

        Instant getLastAt();
    }

    /** Downloads, uploads and deletions since then, per account and repository. */
    @Query("SELECT a.userId AS userId, a.action AS action, a.repository AS repository, "
            + "COUNT(a) AS requests, MAX(a.timestamp) AS lastAt FROM AuditLogEntity a "
            + "WHERE a.timestamp >= :since AND a.userId IS NOT NULL AND a.action IN ('DOWNLOAD', 'UPLOAD', 'DELETE') "
            + "GROUP BY a.userId, a.action, a.repository")
    List<AccountActivity> summarizeActivitySince(@Param("since") Instant since);

    @Query("SELECT MIN(a.timestamp) FROM AuditLogEntity a")
    Optional<Instant> findOldestTimestamp();

    /**
     * Deletes the oldest entries from before {@code cutoff}, at most {@code limit} of
     * them, in a transaction of their own.
     *
     * @return how many were deleted
     */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM audit_log
            WHERE id IN (
                SELECT id FROM audit_log WHERE timestamp < :cutoff ORDER BY timestamp LIMIT :limit)
            """, nativeQuery = true)
    int deleteOldest(@Param("cutoff") Instant cutoff, @Param("limit") int limit);
}
