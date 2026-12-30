package de.bsnsoft.megarepo.tasks;

import de.bsnsoft.megarepo.database.entity.ScheduledTaskEntity;
import de.bsnsoft.megarepo.database.repository.ScheduledTaskJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Drives the {@code scheduled_tasks} table: every pass frees tasks whose instance has died,
 * initialises the next run of tasks that do not have one yet, and starts the tasks that have
 * become due.
 *
 * <p>A task row only carries a {@code next_run} once it has been scheduled. Rows created by a
 * Flyway seed migration start out with {@code next_run = NULL}, so without the initialisation
 * step below they would stay invisible to the scheduler forever — they were only ever picked up
 * after somebody triggered them manually once. Initialising here (rather than in a one-off
 * migration) also covers task rows added by future migrations and tasks that are enabled later.
 *
 * <p>Every instance makes these passes. What a pass reads is only a hint; whether a task may
 * run is decided by {@link TaskRunner#runIfDue}, which only one instance can win.
 */
@Component
public class MegaRepoTaskScheduler {

    private static final Logger log = LoggerFactory.getLogger(MegaRepoTaskScheduler.class);

    private static final Duration LONGEST_FIRST_DELAY = Duration.ofDays(1);

    private final ScheduledTaskJpaRepository taskRepository;
    private final TaskRunner taskRunner;
    private final TaskRunStore store;

    /** Tasks whose cron expression could not be parsed; used to warn once instead of every pass. */
    private final Set<UUID> unschedulable = ConcurrentHashMap.newKeySet();

    public MegaRepoTaskScheduler(
            ScheduledTaskJpaRepository taskRepository, TaskRunner taskRunner, TaskRunStore store) {
        this.taskRepository = taskRepository;
        this.taskRunner = taskRunner;
        this.store = store;
    }

    @Scheduled(fixedDelay = 60_000)
    public void checkAndRunDueTasks() {
        taskRunner.releaseAbandonedRuns();

        var tasks = taskRepository.findAll();
        // After the tasks were read, so that no next run can have been calculated later than this.
        var now = store.now();

        for (var task : tasks) {
            if (!task.isEnabled() || !TaskRunStore.WAITING.equals(task.getCurrentState())) {
                continue;
            }
            if (task.getNextRun() == null) {
                // Never scheduled yet (seeded row, or freshly enabled). Give it its first slot
                // from the cron expression instead of firing it right away: that keeps tasks
                // spread over their configured times rather than stampeding on startup.
                scheduleFirstRun(task);
                continue;
            }
            if (!task.getNextRun().isAfter(now)) {
                try {
                    taskRunner.runIfDue(task.getId());
                } catch (Exception e) {
                    log.error("Failed to run scheduled task '{}': {}", task.getName(), e.getMessage(), e);
                }
            } else {
                correctNextRun(task, now);
            }
        }
    }

    /**
     * A next run is the first slot after the time it was calculated at. So if there is a slot between
     * now and then, it was calculated later than now: by a clock that was ahead and has been set
     * right since. The task would wait until that clock is right again, which can take years.
     *
     * <p>Not so in the first day: migrations let a new task wait for up to that long, whatever its
     * schedule says, so that there is time to look at its settings before it deletes something.
     */
    private void correctNextRun(ScheduledTaskEntity task, Instant now) {
        var cron = task.getCronExpression();
        if (!task.getNextRun().isAfter(now.plus(LONGEST_FIRST_DELAY))
                || cron == null || !CronExpression.isValidExpression(cron)) {
            return;
        }
        taskRunner.calculateNextRun(cron, now)
                .filter(next -> next.isBefore(task.getNextRun()))
                .filter(next -> store.correctNextRun(task.getId(), task.getNextRun(), next))
                .ifPresent(next -> log.warn("Task '{}' was to run at {}, which a wrong clock must have set. It runs at {}",
                        task.getName(), task.getNextRun(), next));
    }

    /**
     * Gives an enabled task without a {@code next_run} its first slot. Tasks without a cron
     * expression stay unscheduled on purpose — they are manual-trigger only.
     */
    private void scheduleFirstRun(ScheduledTaskEntity task) {
        var cron = task.getCronExpression();
        if (cron == null || cron.isBlank()) {
            return;
        }
        if (!CronExpression.isValidExpression(cron)) {
            if (unschedulable.add(task.getId())) {
                log.warn("Task '{}' has an invalid cron expression '{}' and will not run automatically",
                        task.getName(), cron);
            }
            return;
        }
        var next = taskRunner.calculateNextRun(cron, store.now()).orElse(null);
        if (next == null) {
            return;
        }
        store.scheduleFirstRun(task.getId(), next);
        unschedulable.remove(task.getId());
        log.info("Task '{}' had no next run yet, scheduled for {}", task.getName(), next);
    }
}
