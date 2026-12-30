package de.bsnsoft.megarepo.tasks;

import de.bsnsoft.megarepo.database.entity.ScheduledTaskEntity;
import de.bsnsoft.megarepo.database.repository.ScheduledTaskJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MegaRepoTaskSchedulerTest {

    @Mock
    private ScheduledTaskJpaRepository taskRepository;

    @Mock
    private TaskRunStore store;

    @Captor
    private ArgumentCaptor<Instant> firstRun;

    private TaskRunner taskRunner;
    private MegaRepoTaskScheduler scheduler;

    @BeforeEach
    void setUp() {
        // Real runner (its cron arithmetic is under test), spied so runs can be intercepted.
        taskRunner = spy(new TaskRunner(taskRepository, store, Duration.ofMinutes(5)));
        scheduler = new MegaRepoTaskScheduler(taskRepository, taskRunner, store);
        when(store.now()).thenAnswer(call -> Instant.now());
    }

    /**
     * The bug: Flyway-seeded task rows carry next_run = NULL, so the scheduler skipped them
     * forever and they never ran automatically (osTicket #155155).
     */
    @Test
    void seededTaskWithoutNextRun_getsItsFirstRunScheduled() {
        var task = createTask("NVD firewall sync", "security.nvd.sync", "0 0 3 * * ?");
        task.setNextRun(null);
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(store).scheduleFirstRun(eq(task.getId()), firstRun.capture());
        assertTrue(firstRun.getValue().isAfter(Instant.now()), "next run must lie in the future");
    }

    @Test
    void seededTaskWithoutNextRun_isNotRunImmediately() {
        var task = createTask("Cleanup repositories", "repository.cleanup", "0 0 1 * * ?");
        task.setNextRun(null);
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        // Scheduling, not stampeding: several long-dormant tasks must not all fire at once
        // on the first pass after an upgrade.
        verify(taskRunner, never()).runIfDue(any());
    }

    @Test
    void scheduledTaskRunsOnceItsSlotHasPassed() {
        var task = createTask("Purge negative cache", "proxy.negative-cache.purge", "0 */15 * * * ?");
        task.setNextRun(Instant.now().minus(1, ChronoUnit.MINUTES));
        when(taskRepository.findAll()).thenReturn(List.of(task));
        doReturn(true).when(taskRunner).runIfDue(any());

        scheduler.checkAndRunDueTasks();

        verify(taskRunner).runIfDue(task.getId());
    }

    @Test
    void taskWithFutureNextRun_isNotRun() {
        var task = createTask("Compact blob store", "blobstore.compact", "0 0 2 * * ?");
        task.setNextRun(taskRunner.calculateNextRun(task.getCronExpression(), Instant.now()).orElseThrow());
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(taskRunner, never()).runIfDue(any());
        verify(store, never()).scheduleFirstRun(any(), any());
        verify(store, never()).correctNextRun(any(), any(), any());
    }

    /** The clock was 40 days ahead when the task last ran, and is right again. */
    @Test
    void nextRunSetByAClockThatWasAhead_isCorrected() {
        var task = createTask("Compact blob store", "blobstore.compact", "0 0 2 * * ?");
        var wrong = taskRunner.calculateNextRun(task.getCronExpression(), Instant.now().plus(40, ChronoUnit.DAYS))
                .orElseThrow();
        task.setNextRun(wrong);
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(store).correctNextRun(eq(task.getId()), eq(wrong), firstRun.capture());
        assertTrue(firstRun.getValue().isBefore(Instant.now().plus(1, ChronoUnit.DAYS)));
        verify(taskRunner, never()).runIfDue(any());
    }

    /** V24 gives operators 24 hours to look at the retention before the first entries are deleted. */
    @Test
    void firstRunThatAMigrationHasPutOff_staysAsItIs() {
        var task = createTask("Purge old audit log entries", "audit.purge", "0 0 * * * ?");
        task.setNextRun(Instant.now().plus(24, ChronoUnit.HOURS));
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(store, never()).correctNextRun(any(), any(), any());
        verify(taskRunner, never()).runIfDue(any());
    }

    /**
     * Manual-only tasks have no cron expression. A missing next_run must not be read as
     * "due right now", otherwise such a task would fire on every single scheduler pass.
     */
    @Test
    void taskWithoutCronExpression_isNeitherScheduledNorRun() {
        var task = createTask("Manual only", "manual.type", null);
        task.setNextRun(null);
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(taskRunner, never()).runIfDue(any());
        verify(store, never()).scheduleFirstRun(any(), any());
    }

    @Test
    void disabledTaskWithoutNextRun_isNotScheduled() {
        var task = createTask("Disabled", "repository.cleanup", "0 0 1 * * ?");
        task.setNextRun(null);
        task.setEnabled(false);
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(store, never()).scheduleFirstRun(any(), any());
        verify(taskRunner, never()).runIfDue(any());
    }

    @Test
    void runningTaskWithoutNextRun_isLeftAlone() {
        var task = createTask("Running", "repository.cleanup", "0 0 1 * * ?");
        task.setNextRun(null);
        task.setCurrentState("RUNNING");
        when(taskRepository.findAll()).thenReturn(List.of(task));

        scheduler.checkAndRunDueTasks();

        verify(store, never()).scheduleFirstRun(any(), any());
        verify(taskRunner, never()).runIfDue(any());
    }

    /** So that a task whose instance has died is seen as free in the same pass. */
    @Test
    void everyPassFirstFreesAbandonedTasks() {
        when(taskRepository.findAll()).thenReturn(List.of());

        scheduler.checkAndRunDueTasks();

        var order = inOrder(store, taskRepository);
        order.verify(store).releaseAbandoned(any(), any(), any());
        order.verify(taskRepository).findAll();
    }

    @Test
    void taskWithBrokenCronExpression_isSkippedWithoutFailingThePass() {
        var broken = createTask("Broken", "repository.cleanup", "definitely not a cron");
        broken.setNextRun(null);
        var due = createTask("Due", "proxy.negative-cache.purge", "0 */15 * * * ?");
        due.setNextRun(Instant.now().minus(1, ChronoUnit.MINUTES));
        when(taskRepository.findAll()).thenReturn(List.of(broken, due));
        doReturn(true).when(taskRunner).runIfDue(any());

        scheduler.checkAndRunDueTasks();
        scheduler.checkAndRunDueTasks();

        verify(store, never()).scheduleFirstRun(any(), any());
        // The broken row must not stop the rest of the pass.
        verify(taskRunner, never()).runIfDue(broken.getId());
        verify(taskRunner, times(2)).runIfDue(due.getId());
    }

    /** All cron expressions seeded by the Flyway migrations must be parseable by Spring. */
    @Test
    void seededCronExpressionsAreSchedulable() {
        for (var cron : List.of("0 0 1 * * ?", "0 0 2 * * ?", "0 */15 * * * ?", "0 0 3 * * ?")) {
            var task = createTask("Seeded", "some.type", cron);
            task.setNextRun(null);
            when(taskRepository.findAll()).thenReturn(List.of(task));

            scheduler.checkAndRunDueTasks();

            verify(store).scheduleFirstRun(eq(task.getId()), any());
        }
    }

    private ScheduledTaskEntity createTask(String name, String type, String cron) {
        var task = new ScheduledTaskEntity();
        task.setId(UUID.randomUUID());
        task.setName(name);
        task.setType(type);
        task.setCronExpression(cron);
        task.setEnabled(true);
        task.setCurrentState("WAITING");
        task.setCreatedAt(Instant.now());
        return task;
    }
}
