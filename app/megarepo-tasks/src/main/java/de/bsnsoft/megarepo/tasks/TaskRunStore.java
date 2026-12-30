package de.bsnsoft.megarepo.tasks;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The state of task runs in {@code scheduled_tasks}, which is also the lock between
 * instances: a task whose state is not {@code WAITING} belongs to the run in
 * {@code run_id} until {@code lease_until}.
 *
 * <p>Every method is one statement that is committed right away, and touches only the
 * columns it is about. Saving the whole entity instead would write back whatever state
 * was read earlier and could undo what another instance has done since.
 *
 * <p>All times come from the database, so instances whose clocks differ still agree.
 */
@Component
class TaskRunStore {

    static final String WAITING = "WAITING";
    static final String RUNNING = "RUNNING";
    static final String STOPPING = "STOPPING";

    private final JdbcTemplate jdbcTemplate;

    TaskRunStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Takes the task for a run, unless it, or another task of the same type, is running.
     *
     * @param onlyIfDue also require that the task is enabled and due. The scheduler
     *     needs this checked here: what it read earlier may be a run that another
     *     instance has finished in the meantime.
     * @return whether the run may start
     */
    boolean claim(UUID taskId, UUID runId, Duration lease, boolean onlyIfDue) {
        try {
            return jdbcTemplate.update("""
                    UPDATE scheduled_tasks t
                    SET current_state = 'RUNNING', message = NULL, run_id = ?,
                        lease_until = now() + ? * INTERVAL '1 millisecond'
                    WHERE t.id = ?
                      AND t.current_state = 'WAITING'
                      AND (NOT ? OR (t.enabled AND t.next_run <= now()))
                      AND NOT EXISTS (
                          SELECT 1 FROM scheduled_tasks other
                          WHERE other.type = t.type AND other.current_state <> 'WAITING')
                    """, runId, lease.toMillis(), taskId, onlyIfDue) == 1;
        } catch (DuplicateKeyException e) {
            // Another instance claimed a task of this type at the same moment;
            // uq_scheduled_tasks_active_type let only one of the two through.
            return false;
        }
    }

    /**
     * Extends the lease of a run.
     *
     * @return the state of the task, or empty if it no longer belongs to this run
     */
    Optional<String> renew(UUID taskId, UUID runId, Duration lease) {
        return jdbcTemplate.queryForList("""
                UPDATE scheduled_tasks SET lease_until = now() + ? * INTERVAL '1 millisecond'
                WHERE id = ? AND run_id = ?
                RETURNING current_state
                """, String.class, lease.toMillis(), taskId, runId).stream().findFirst();
    }

    /** Records the outcome of a run and frees the task. */
    void finish(UUID taskId, UUID runId, String result, String message, Instant nextRun) {
        jdbcTemplate.update("""
                UPDATE scheduled_tasks
                SET current_state = 'WAITING', run_id = NULL, lease_until = NULL,
                    last_run = now(), last_run_result = ?, message = ?, next_run = ?
                WHERE id = ? AND run_id = ?
                """, result, message, timestamp(nextRun), taskId, runId);
    }

    /** Frees a task whose run was cut short, leaving {@code next_run} alone so that it is still due. */
    void giveBack(UUID taskId, UUID runId, String result, String message) {
        jdbcTemplate.update("""
                UPDATE scheduled_tasks
                SET current_state = 'WAITING', run_id = NULL, lease_until = NULL,
                    last_run = now(), last_run_result = ?, message = ?
                WHERE id = ? AND run_id = ?
                """, result, message, taskId, runId);
    }

    /**
     * Frees the tasks whose lease has run out: the instance running them has died or
     * has lost the database.
     *
     * <p>So do leases nobody can have taken with a clock that is right. An instance that is still
     * there extends its lease, and makes it an ordinary one by that.
     *
     * @param lease how long a lease is in this instance. It may be another in others
     * @return their names
     */
    List<String> releaseAbandoned(Duration lease, String result, String message) {
        return jdbcTemplate.queryForList("""
                UPDATE scheduled_tasks
                SET current_state = 'WAITING', run_id = NULL, lease_until = NULL,
                    last_run_result = ?, message = ?
                WHERE current_state <> 'WAITING'
                  AND (lease_until IS NULL OR lease_until < now()
                       OR lease_until > now() + INTERVAL '1 day' + ? * INTERVAL '1 millisecond')
                RETURNING name
                """, String.class, result, message, lease.toMillis());
    }

    /** Asks the instance running the task, whichever it is, to stop it. */
    void requestStop(UUID taskId) {
        jdbcTemplate.update(
                "UPDATE scheduled_tasks SET current_state = 'STOPPING' WHERE id = ? AND current_state = 'RUNNING'",
                taskId);
    }

    /**
     * Changes what an operator can change about a task.
     *
     * @return {@code false} if it is running: the end of the run would write the next slot of
     *     the old schedule
     */
    boolean reschedule(UUID taskId, String name, String cronExpression, boolean enabled, Instant nextRun) {
        return jdbcTemplate.update("""
                UPDATE scheduled_tasks SET name = ?, cron_expression = ?, enabled = ?, next_run = ?
                WHERE id = ? AND current_state = 'WAITING'
                """, name, cronExpression, enabled, timestamp(nextRun), taskId) == 1;
    }

    /** Sets the first run of a task that has none yet. */
    void scheduleFirstRun(UUID taskId, Instant nextRun) {
        jdbcTemplate.update(
                "UPDATE scheduled_tasks SET next_run = ? WHERE id = ? AND next_run IS NULL",
                timestamp(nextRun), taskId);
    }

    /** @return {@code false} if the task has been given another next run in the meantime */
    boolean correctNextRun(UUID taskId, Instant wrong, Instant right) {
        return jdbcTemplate.update("""
                UPDATE scheduled_tasks SET next_run = ?
                WHERE id = ? AND current_state = 'WAITING' AND next_run = ?
                """, timestamp(right), taskId, timestamp(wrong)) == 1;
    }

    Instant now() {
        return jdbcTemplate.queryForObject("SELECT now()", OffsetDateTime.class).toInstant();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
