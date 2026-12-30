package de.bsnsoft.megarepo.tasks;

import de.bsnsoft.megarepo.core.exception.ConflictException;
import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.database.entity.ScheduledTaskEntity;
import de.bsnsoft.megarepo.database.repository.ScheduledTaskJpaRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Who runs a task, and what is known about it meanwhile.
 *
 * <p>Each {@link TaskRunner} here stands for one instance of the application. They share
 * nothing but the database, as in production.
 */
@SpringBootTest(classes = TaskDatabase.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TaskRunnerTest {

    private static final Duration LONG_LEASE = Duration.ofMinutes(5);
    private static final Duration SHORT_LEASE = Duration.ofSeconds(1);
    private static final String TYPE = "test.type";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TaskDatabase.configure(registry);
    }

    @Autowired
    private ScheduledTaskJpaRepository tasks;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<TaskRunner> instances = new ArrayList<>();
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch mayEnd = new CountDownLatch(1);

    @BeforeEach
    void reset() {
        tasks.deleteAllInBatch();
    }

    @AfterEach
    void stopInstances() {
        mayEnd.countDown();
        instances.forEach(TaskRunner::stop);
    }

    @Test
    @DisplayName("RUNNING is visible to everybody while the handler runs, and no transaction surrounds it")
    void runningIsVisible() throws Exception {
        var task = dueTask(TYPE);
        var inTransaction = new AtomicBoolean(true);
        var instance = instance(LONG_LEASE, () -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            waitForEnd();
        });

        assertThat(instance.runIfDue(task)).isTrue();

        assertThat(state(task)).isEqualTo("RUNNING");
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(inTransaction).isFalse();
        assertThat(state(task)).isEqualTo("RUNNING");

        mayEnd.countDown();
        awaitWaiting(task);
        assertThat(load(task).getLastRunResult()).isEqualTo("OK");
        assertThat(load(task).getLastRun()).isNotNull();
        assertThat(load(task).getNextRun()).isAfter(Instant.now());
    }

    /**
     * It used to be started again every minute: a failing database call marked the
     * transaction around the run for rollback, and the next run could not be stored.
     */
    @Test
    @DisplayName("a task that fails in the database is due again at its next slot, not at once")
    void failureWaitsForTheNextSlot() {
        var task = dueTask(TYPE);
        var runs = new AtomicInteger();
        var instance = instance(LONG_LEASE, () -> {
            runs.incrementAndGet();
            jdbcTemplate.execute("SELECT * FROM a_table_that_does_not_exist");
        });

        assertThat(instance.runIfDue(task)).isTrue();
        awaitWaiting(task);

        assertThat(load(task).getLastRunResult()).isEqualTo("ERROR");
        assertThat(load(task).getMessage()).contains("a_table_that_does_not_exist");
        assertThat(load(task).getNextRun()).isAfter(Instant.now());
        assertThat(instance.runIfDue(task)).isFalse();
        assertThat(runs).hasValue(1);
    }

    @Test
    @DisplayName("errors, too, and messages PostgreSQL cannot store, end the run")
    void everyFailureIsRecorded() {
        var task = dueTask(TYPE);
        var instance = instance(LONG_LEASE, () -> {
            throw new StackOverflowError("NUL \0 in the message");
        });

        instance.runNow(task);
        awaitWaiting(task);

        assertThat(load(task).getLastRunResult()).isEqualTo("ERROR");
        assertThat(load(task).getMessage()).isEqualTo("NUL  in the message");
    }

    @Test
    @DisplayName("a task without a handler is recorded as failed")
    void unknownTaskType() {
        var task = dueTask("unknown.type");

        instance(LONG_LEASE, () -> {}).runNow(task);
        awaitWaiting(task);

        assertThat(load(task).getLastRunResult()).isEqualTo("ERROR");
        assertThat(load(task).getMessage()).contains("unknown.type");
    }

    @Test
    void missingTask() {
        var instance = instance(LONG_LEASE, () -> {});

        assertThatThrownBy(() -> instance.runNow(UUID.randomUUID())).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("several instances that find the same task due run it once")
    void onlyOneInstanceRunsATask() throws Exception {
        var runs = new AtomicInteger();
        var all = List.of(
                instance(LONG_LEASE, runs::incrementAndGet),
                instance(LONG_LEASE, runs::incrementAndGet),
                instance(LONG_LEASE, runs::incrementAndGet));

        for (int round = 1; round <= 30; round++) {
            var task = dueTask(TYPE);
            var together = new CyclicBarrier(all.size() * 2);
            try (var threads = Executors.newFixedThreadPool(all.size() * 2)) {
                for (int i = 0; i < all.size() * 2; i++) {
                    var instance = all.get(i % all.size());
                    boolean late = i >= all.size();
                    threads.submit(() -> {
                        together.await();
                        if (late) {
                            // The other instance has already finished when this one, which
                            // read "due" at the same time, gets to it.
                            Thread.sleep(20);
                        }
                        return instance.runIfDue(task);
                    });
                }
            }
            awaitWaiting(task);
            assertThat(runs).hasValue(round);
            tasks.deleteAllInBatch();
        }
    }

    @Test
    @DisplayName("two tasks of the same type never run at the same time")
    void sameTypeExcludesEachOther() throws Exception {
        var first = dueTask(TYPE);
        var second = dueTask(TYPE);
        var a = instance(LONG_LEASE, this::waitForEnd);
        var b = instance(LONG_LEASE, () -> {});

        a.runNow(first);
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(b.runIfDue(second)).isFalse();
        assertThatThrownBy(() -> b.runNow(second)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> a.runNow(first)).isInstanceOf(ConflictException.class);

        mayEnd.countDown();
        awaitWaiting(first);
        assertThat(b.runIfDue(second)).isTrue();
    }

    @Test
    @DisplayName("a run that takes longer than its lease keeps the task")
    void leaseIsExtended() throws Exception {
        var task = dueTask(TYPE);
        var a = instance(SHORT_LEASE, this::waitForEnd);
        var b = instance(SHORT_LEASE, () -> {});
        a.runIfDue(task);
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        long end = System.nanoTime() + SHORT_LEASE.multipliedBy(3).toNanos();
        while (System.nanoTime() < end) {
            b.releaseAbandonedRuns();
            assertThat(b.runIfDue(task)).isFalse();
            Thread.sleep(50);
        }
    }

    @Test
    @DisplayName("a moment without memory does not cost a task its lease")
    void leaseIsExtendedAfterAnError() throws Exception {
        var task = dueTask(TYPE);
        var first = new AtomicBoolean(true);
        var instance = new TaskRunner(tasks, new TaskRunStore(jdbcTemplate) {
            @Override
            Optional<String> renew(UUID taskId, UUID runId, Duration lease) {
                if (first.getAndSet(false)) {
                    throw new OutOfMemoryError("Java heap space");
                }
                return super.renew(taskId, runId, lease);
            }
        }, SHORT_LEASE);
        instance.registerHandler(TYPE, this::waitForEnd);
        instance.start();
        instances.add(instance);
        instance.runIfDue(task);

        Thread.sleep(SHORT_LEASE.toMillis() * 3 / 2);

        instance.releaseAbandonedRuns();
        assertThat(state(task)).isEqualTo("RUNNING");
    }

    @Test
    @DisplayName("a task whose instance has died runs again once the lease has ended")
    void abandonedTaskIsFreed() {
        var task = dueTask(TYPE);
        // What a killed instance leaves behind: a claim that nobody extends.
        var claimed = new TaskRunStore(jdbcTemplate).claim(task, UUID.randomUUID(), SHORT_LEASE, true);
        assertThat(claimed).isTrue();
        var runs = new AtomicInteger();
        var instance = instance(LONG_LEASE, runs::incrementAndGet);

        instance.releaseAbandonedRuns();
        assertThat(instance.runIfDue(task)).isFalse();

        await(() -> {
            instance.releaseAbandonedRuns();
            return state(task).equals("WAITING");
        });
        assertThat(load(task).getLastRunResult()).isEqualTo("ERROR");
        assertThat(load(task).getMessage()).contains("stopped responding");
        assertThat(instance.runIfDue(task)).isTrue();
        await(() -> runs.get() == 1);
    }

    @Test
    @DisplayName("a clock that was ahead when a task ran, or its instance died, keeps no task from running")
    void clockSetRight() {
        var task = dueTask(TYPE);
        var store = new TaskRunStore(jdbcTemplate);
        assertThat(store.claim(task, UUID.randomUUID(), LONG_LEASE, true)).isTrue();
        jdbcTemplate.update("""
                UPDATE scheduled_tasks SET lease_until = lease_until + INTERVAL '40 days',
                    next_run = date_trunc('day', now()) + INTERVAL '40 days 1 hour'
                """);
        var instance = instance(LONG_LEASE, () -> {});

        var scheduler = new MegaRepoTaskScheduler(tasks, instance, store);
        scheduler.checkAndRunDueTasks();

        assertThat(state(task)).isEqualTo("WAITING");
        assertThat(load(task).getNextRun()).isBefore(Instant.now().plus(1, ChronoUnit.DAYS));
    }

    @Test
    @DisplayName("a run that lost its task is interrupted and leaves the state to its successor")
    void lostLease() throws Exception {
        var task = dueTask(TYPE);
        var interrupted = new CountDownLatch(1);
        var a = instance(SHORT_LEASE, () -> waitForInterrupt(interrupted));
        a.runIfDue(task);
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        // As if this instance had been frozen for longer than the lease.
        var successor = UUID.randomUUID();
        jdbcTemplate.update("UPDATE scheduled_tasks SET run_id = ? WHERE id = ?", successor, task);

        assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue();
        a.stop();
        assertThat(state(task)).isEqualTo("RUNNING");
        assertThat(jdbcTemplate.queryForObject("SELECT run_id FROM scheduled_tasks", UUID.class)).isEqualTo(successor);
    }

    @Test
    @DisplayName("a stop request reaches the instance running the task, which keeps it until it has ended")
    void stopFromAnotherInstance() throws Exception {
        var task = dueTask(TYPE);
        var interrupted = new CountDownLatch(1);
        var a = instance(SHORT_LEASE, () -> {
            waitForInterrupt(interrupted);
            waitForEnd();
        });
        var b = instance(SHORT_LEASE, () -> {});
        a.runIfDue(task);
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        b.requestStop(task);

        assertThat(state(task)).isEqualTo("STOPPING");
        assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> b.runNow(task)).isInstanceOf(ConflictException.class);

        mayEnd.countDown();
        awaitWaiting(task);
        assertThat(load(task).getLastRunResult()).isEqualTo("STOPPED");
        assertThat(load(task).getNextRun()).isAfter(Instant.now());
    }

    @Test
    void stoppingATaskThatDoesNotRunChangesNothing() {
        var task = dueTask(TYPE);

        instance(LONG_LEASE, () -> {}).requestStop(task);

        assertThat(state(task)).isEqualTo("WAITING");
    }

    @Test
    @DisplayName("a shutdown interrupts the task and hands it over at once")
    void shutdown() throws Exception {
        var task = dueTask(TYPE);
        var interrupted = new CountDownLatch(1);
        var runs = new AtomicInteger();
        var a = instance(LONG_LEASE, () -> waitForInterrupt(interrupted));
        var b = instance(LONG_LEASE, runs::incrementAndGet);
        a.runIfDue(task);
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

        a.stop();

        assertThat(interrupted.getCount()).isZero();
        assertThat(state(task)).isEqualTo("WAITING");
        assertThat(load(task).getMessage()).contains("shutdown");
        assertThat(a.runIfDue(task)).isFalse();
        assertThat(b.runIfDue(task)).isTrue();
        await(() -> runs.get() == 1);
    }

    /** Spring's test framework, for one, stops and starts the beans of a context it keeps. */
    @Test
    void canBeStartedAgain() {
        var task = dueTask(TYPE);
        var runs = new AtomicInteger();
        var instance = instance(LONG_LEASE, runs::incrementAndGet);

        instance.stop();
        instance.start();

        assertThat(instance.runIfDue(task)).isTrue();
        await(() -> runs.get() == 1);
    }

    @Test
    @DisplayName("disabled tasks only run when somebody starts them")
    void disabledTask() {
        var task = dueTask(TYPE);
        jdbcTemplate.update("UPDATE scheduled_tasks SET enabled = FALSE");
        var runs = new AtomicInteger();
        var instance = instance(LONG_LEASE, runs::incrementAndGet);

        assertThat(instance.runIfDue(task)).isFalse();
        instance.runNow(task);
        await(() -> runs.get() == 1);
    }

    private TaskRunner instance(Duration lease, Runnable handler) {
        var instance = new TaskRunner(tasks, new TaskRunStore(jdbcTemplate), lease);
        instance.registerHandler(TYPE, handler);
        instance.start();
        instances.add(instance);
        return instance;
    }

    private UUID dueTask(String type) {
        var task = new ScheduledTaskEntity();
        task.setName("Test task");
        task.setType(type);
        task.setCronExpression("0 0 1 * * ?");
        task.setNextRun(Instant.now().minus(1, ChronoUnit.MINUTES));
        task.setCreatedAt(Instant.now());
        return tasks.save(task).getId();
    }

    private void waitForEnd() {
        started.countDown();
        try {
            mayEnd.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void waitForInterrupt(CountDownLatch interrupted) {
        started.countDown();
        try {
            Thread.sleep(30_000);
        } catch (InterruptedException e) {
            interrupted.countDown();
        }
    }

    private ScheduledTaskEntity load(UUID task) {
        return tasks.findById(task).orElseThrow();
    }

    private String state(UUID task) {
        return load(task).getCurrentState();
    }

    private void awaitWaiting(UUID task) {
        await(() -> state(task).equals("WAITING"));
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
