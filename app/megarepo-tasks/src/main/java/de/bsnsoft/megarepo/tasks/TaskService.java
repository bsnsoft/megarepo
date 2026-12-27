package de.bsnsoft.megarepo.tasks;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.database.entity.ScheduledTaskEntity;
import de.bsnsoft.megarepo.database.repository.ScheduledTaskJpaRepository;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class TaskService {

    private final ScheduledTaskJpaRepository taskRepository;
    private final TaskRunner taskRunner;

    public TaskService(ScheduledTaskJpaRepository taskRepository, TaskRunner taskRunner) {
        this.taskRepository = taskRepository;
        this.taskRunner = taskRunner;
    }

    public List<ScheduledTaskEntity> listTasks() {
        return taskRepository.findAll();
    }

    public Optional<ScheduledTaskEntity> getTask(UUID id) {
        return taskRepository.findById(id);
    }

    /**
     * Changes a task; its next run follows from the new schedule at once.
     *
     * @param cronExpression {@code null} or blank if the task only runs when somebody starts it
     */
    public void update(UUID id, String name, String cronExpression, boolean enabled) {
        requireValidSchedule(cronExpression);
        taskRunner.reschedule(
                id, name, cronExpression == null || cronExpression.isBlank() ? null : cronExpression, enabled);
    }

    /** Without this check a task would be created that never runs, and only the log would say so. */
    public void requireValidSchedule(String cronExpression) {
        if (cronExpression != null && !cronExpression.isBlank()
                && !CronExpression.isValidExpression(cronExpression)) {
            throw new ValidationException(("'%s' is not a valid schedule. Expected six fields: second, minute, hour, "
                    + "day of month, month, day of week, for example 0 0 3 * * ?").formatted(cronExpression));
        }
    }

    /** Starts the task in the background; its state tells when it is done. */
    public void triggerTask(UUID id) {
        taskRunner.runNow(id);
    }

    /** Asks a running task to stop. It stays locked until it has really ended. */
    public void stopTask(UUID id) {
        if (!taskRepository.existsById(id)) {
            throw new NotFoundException("Scheduled task not found: " + id);
        }
        taskRunner.requestStop(id);
    }
}
