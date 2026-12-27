package de.bsnsoft.megarepo.tasks.cleanup;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Which repositories a cleanup policy applies to. A policy without any deletes nothing. */
@Component
public class CleanupAssignments {

    private final JdbcTemplate jdbcTemplate;

    public CleanupAssignments(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<String> repositoryNames(String policyName) {
        return jdbcTemplate.queryForList(
                """
                SELECT r.name FROM repository_cleanup_policies a JOIN repositories r ON r.id = a.repository_id
                WHERE a.policy_name = ? ORDER BY r.name
                """,
                String.class,
                policyName);
    }

    List<UUID> repositoryIds(String policyName) {
        return jdbcTemplate.queryForList(
                "SELECT repository_id FROM repository_cleanup_policies WHERE policy_name = ?",
                UUID.class,
                policyName);
    }

    /** From now on the policy applies to these repositories and no others. */
    @Transactional
    public void replace(String policyName, Collection<UUID> repositoryIds) {
        jdbcTemplate.update("DELETE FROM repository_cleanup_policies WHERE policy_name = ?", policyName);
        repositoryIds.stream().distinct().forEach(repositoryId -> jdbcTemplate.update(
                "INSERT INTO repository_cleanup_policies (repository_id, policy_name) VALUES (?, ?)",
                repositoryId, policyName));
    }
}
