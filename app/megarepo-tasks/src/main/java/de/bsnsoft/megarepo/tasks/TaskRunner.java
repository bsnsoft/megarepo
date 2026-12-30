package de.bsnsoft.megarepo.tasks;

import de.bsnsoft.megarepo.core.exception.ConflictException;
import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.database.entity.ScheduledTaskEntity;
import de.bsnsoft.megarepo.database.repository.ScheduledTaskJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Runs the handlers registered for the task types, each run in a thread of its own.
 *
 * <p>A run has three steps, committed separately. It <b>claims</b> the task, which makes
 * {@code RUNNING} visible and keeps every other run out, in this instance or another. It
 * calls the <b>handler</b>, without a transaction around it: a handler may take hours, and
 * decides itself what belongs into one transaction. It <b>records</b> the outcome together
 * with the next run, so a task that fails is due again at its next slot and not at once.
 *
 * <p>The claim is a lease, extended while the handler runs. If the instance dies, the lease
 * ends and the scheduler of any instance frees the task; as its run was never recorded, it
 * is still due and starts again.
 *
 * <p>A run is stopped by interrupting its thread: when an operator asks for it, when this
 * instance shuts down, and when the lease was lost. A handler that takes long should
 * therefore check for interruption now and then.
 */
@Service
@EnableConfigurationProperties(TaskProperties.class)
public class TaskRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TaskRunner.class);

    static final String RESULT_OK = "OK";
    static final String RESULT_ERROR = "ERROR";
    static final String RESULT_STOPPED = "STOPPED";

    /** How often a lease is extended before it would run out. */
    private static final int RENEWALS_PER_LEASE = 10;
    /** Docker kills a container ten seconds after asking it to stop. */
    private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(5);
    private static final int MAX_MESSAGE_LENGTH = 2000;

    private final ScheduledTaskJpaRepository taskRepository;
    private final TaskRunStore store;
    private final Duration lease;
    private final Map<String, Runnable> handlers = new ConcurrentHashMap<>();
    private final Map<UUID, Run> activeRuns = new ConcurrentHashMap<>();
    private volatile ExecutorService executor;
    private volatile ScheduledExecutorService heartbeat;
    private volatile boolean accepting;

    @Autowired
    public TaskRunner(ScheduledTaskJpaRepository taskRepository, TaskRunStore store, TaskProperties properties) {
        this(taskRepository, store, properties.leaseDuration());
    }

    TaskRunner(ScheduledTaskJpaRepository taskRepository, TaskRunStore store, Duration lease) {
        this.taskRepository = taskRepository;
        this.store = store;
        this.lease = lease;
    }

    public void registerHandler(String taskType, Runnable handler) {
        handlers.put(taskType, handler);
        log.info("Registered task handler for type: {}", taskType);
    }

    /**
     * Starts the task in the background if it is enabled, due and not running anywhere.
     *
     * @return whether this call started it
     */
    public boolean runIfDue(UUID taskId) {
        return start(load(taskId), true);
    }

    /**
     * Starts the task in the background, whatever its schedule says.
     *
     * @throws ConflictException if it, or another task of the same type, is running
     */
    public void runNow(UUID taskId) {
        var task = load(taskId);
        releaseAbandonedRuns();
        if (!start(task, false)) {
            throw new ConflictException("A task of type '" + task.getType() + "' is already running");
        }
    }

    /** Stops the task if it is running, in this instance or another. It ends when its handler reacts. */
    public void requestStop(UUID taskId) {
        store.requestStop(taskId);
        activeRuns.values().stream()
                .filter(run -> run.taskId.equals(taskId))
                .forEach(run -> run.interrupt(Interruption.STOP_REQUESTED));
    }

    /** Frees tasks whose instance has died. */
    void releaseAbandonedRuns() {
        var names = store.releaseAbandoned(lease, RESULT_ERROR, "The instance running this task stopped responding");
        for (var name : names) {
            log.warn("Task '{}' was abandoned by the instance running it and is free again", name);
        }
    }

    private ScheduledTaskEntity load(UUID taskId) {
        return taskRepository.findById(taskId)
                .orElseThrow(() -> new NotFoundException("Scheduled task not found: " + taskId));
    }

    private boolean start(ScheduledTaskEntity task, boolean onlyIfDue) {
        if (!accepting) {
            return false;
        }
        var run = new Run(task);
        if (!store.claim(run.taskId, run.id, lease, onlyIfDue)) {
            return false;
        }
        activeRuns.put(run.id, run);
        if (!accepting) {
            // stop() may have looked at the active runs just before this one was added.
            run.interrupt(Interruption.SHUTDOWN);
        }
        try {
            executor.execute(() -> execute(run));
        } catch (RejectedExecutionException e) {
            run.interrupt(Interruption.SHUTDOWN);
            conclude(run, null);
            return false;
        }
        return true;
    }

    private void execute(Run run) {
        log.info("Task '{}' (type={}) started", run.name, run.type);
        Throwable failure = null;
        if (run.begin()) {
            try {
                var handler = handlers.get(run.type);
                if (handler == null) {
                    throw new IllegalStateException("No handler registered for task type: " + run.type);
                }
                handler.run();
            } catch (Throwable t) {
                // Errors as well: an OutOfMemoryError must not leave the task locked.
                failure = t;
            }
        }
        conclude(run, failure);
    }

    private void conclude(Run run, Throwable failure) {
        var interruption = run.end();
        try {
            if (interruption != null) {
                recordInterruption(run, interruption);
            } else if (failure != null) {
                log.error("Task '{}' (type={}) failed: {}", run.name, run.type, failure.getMessage(), failure);
                store.finish(run.taskId, run.id, RESULT_ERROR, describe(failure), nextRun(run));
            } else {
                store.finish(run.taskId, run.id, RESULT_OK, null, nextRun(run));
                log.info("Task '{}' (type={}) completed successfully", run.name, run.type);
            }
        } catch (RuntimeException e) {
            log.error("Could not record the outcome of task '{}'; it is free again when its lease ends",
                    run.name, e);
        } finally {
            activeRuns.remove(run.id);
        }
    }

    private void recordInterruption(Run run, Interruption interruption) {
        switch (interruption) {
            case STOP_REQUESTED -> {
                store.finish(run.taskId, run.id, RESULT_STOPPED, "Stopped on request", nextRun(run));
                log.info("Task '{}' was stopped on request", run.name);
            }
            case SHUTDOWN -> {
                store.giveBack(run.taskId, run.id, RESULT_STOPPED, "Interrupted by a shutdown");
                log.info("Task '{}' was interrupted by the shutdown", run.name);
            }
            // The task belongs to somebody else now, or is about to.
            case LEASE_LOST -> log.warn("Task '{}' ended after losing its lease; its result is not recorded", run.name);
        }
    }

    private Instant nextRun(Run run) {
        return calculateNextRun(run.cronExpression, store.now()).orElse(null);
    }

    /**
     * Changes name, schedule and whether the task runs by itself.
     *
     * @throws ConflictException if it is running
     */
    void reschedule(UUID taskId, String name, String cronExpression, boolean enabled) {
        load(taskId);
        releaseAbandonedRuns();
        var next = enabled ? calculateNextRun(cronExpression, store.now()).orElse(null) : null;
        if (!store.reschedule(taskId, name, cronExpression, enabled, next)) {
            throw new ConflictException("The task is running. Change it when it has ended, or stop it first");
        }
    }

    Optional<Instant> calculateNextRun(String cronExpression, Instant after) {
        if (cronExpression == null || cronExpression.isBlank()) {
            return Optional.empty();
        }
        try {
            var next = CronExpression.parse(cronExpression).next(after.atZone(ZoneOffset.UTC));
            return next != null ? Optional.of(next.toInstant()) : Optional.empty();
        } catch (IllegalArgumentException e) {
            log.warn("Invalid cron expression '{}': {}", cronExpression, e.getMessage());
            return Optional.empty();
        }
    }

    /** Extends the leases of the active runs, and notices stop requests made in other instances. */
    void renewLeases() {
        for (var run : activeRuns.values()) {
            long asked = System.nanoTime();
            try {
                var state = store.renew(run.taskId, run.id, lease);
                if (state.isEmpty()) {
                    run.interrupt(Interruption.LEASE_LOST);
                } else {
                    run.leaseRenewedAt = asked;
                    if (TaskRunStore.STOPPING.equals(state.get())) {
                        run.interrupt(Interruption.STOP_REQUESTED);
                    }
                }
            } catch (RuntimeException | OutOfMemoryError e) {
                // Whatever got out of here would end all further renewals.
                log.warn("Could not extend the lease of task '{}': {}", run.name, e.toString());
                if (asked - run.leaseRenewedAt >= lease.toNanos()) {
                    // Another instance may be running the task by now.
                    run.interrupt(Interruption.LEASE_LOST);
                }
            }
        }
    }

    @Override
    public void start() {
        executor = Executors.newCachedThreadPool(threads("task-"));
        heartbeat = Executors.newSingleThreadScheduledExecutor(threads("task-heartbeat-"));
        long interval = lease.dividedBy(RENEWALS_PER_LEASE).toMillis();
        heartbeat.scheduleWithFixedDelay(this::renewLeases, interval, interval, TimeUnit.MILLISECONDS);
        accepting = true;
    }

    /** Runs first in the shutdown, while everything the handlers need is still there. */
    @Override
    public void stop() {
        accepting = false;
        activeRuns.values().forEach(run -> run.interrupt(Interruption.SHUTDOWN));
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_GRACE.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("{} task(s) still running at shutdown; they can run again when their lease ends",
                        activeRuns.size());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        heartbeat.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return accepting;
    }

    boolean hasHandler(String taskType) {
        return handlers.containsKey(taskType);
    }

    private static String describe(Throwable failure) {
        var message = failure.getMessage() != null ? failure.getMessage() : failure.getClass().getSimpleName();
        // PostgreSQL does not store NUL, and an outcome that cannot be stored would keep the task locked.
        message = message.replace("\0", "");
        return message.length() <= MAX_MESSAGE_LENGTH ? message : message.substring(0, MAX_MESSAGE_LENGTH);
    }

    private static ThreadFactory threads(String prefix) {
        return Thread.ofPlatform().daemon().name(prefix, 1).factory();
    }

    private enum Interruption { STOP_REQUESTED, SHUTDOWN, LEASE_LOST }

    /** One run in this instance. */
    private static final class Run {

        private final UUID id = UUID.randomUUID();
        private final UUID taskId;
        private final String name;
        private final String type;
        private final String cronExpression;
        private volatile long leaseRenewedAt = System.nanoTime();

        private Thread thread;
        private Interruption interruption;
        private boolean ended;

        private Run(ScheduledTaskEntity task) {
            this.taskId = task.getId();
            this.name = task.getName();
            this.type = task.getType();
            this.cronExpression = task.getCronExpression();
        }

        /** Returns whether the handler should be called at all. */
        private synchronized boolean begin() {
            thread = Thread.currentThread();
            return interruption == null;
        }

        private synchronized void interrupt(Interruption reason) {
            if (ended || interruption != null) {
                return;
            }
            interruption = reason;
            if (thread != null) {
                thread.interrupt();
            }
        }

        /** After this the thread is not interrupted any more, so the outcome can be stored. */
        private synchronized Interruption end() {
            ended = true;
            if (thread != null) {
                Thread.interrupted();
            }
            return interruption;
        }
    }
}
