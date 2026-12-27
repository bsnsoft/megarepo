package de.bsnsoft.megarepo.tasks;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.database.entity.ScheduledTaskEntity;
import de.bsnsoft.megarepo.database.repository.ScheduledTaskJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TaskServiceTest {

    @Mock
    private ScheduledTaskJpaRepository taskRepository;

    @Mock
    private TaskRunner taskRunner;

    private TaskService taskService;

    @BeforeEach
    void setUp() {
        taskService = new TaskService(taskRepository, taskRunner);
    }

    @Test
    void listTasks_returnsAll() {
        var task1 = createTask(UUID.randomUUID(), "cleanup");
        var task2 = createTask(UUID.randomUUID(), "compact");
        when(taskRepository.findAll()).thenReturn(List.of(task1, task2));

        var result = taskService.listTasks();

        assertEquals(2, result.size());
    }

    @Test
    void getTask_returnsById() {
        var taskId = UUID.randomUUID();
        var task = createTask(taskId, "cleanup");
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));

        var result = taskService.getTask(taskId);

        assertTrue(result.isPresent());
        assertEquals(taskId, result.get().getId());
    }

    @Test
    void triggerTask_startsTheTaskWhateverItsSchedule() {
        var taskId = UUID.randomUUID();

        taskService.triggerTask(taskId);

        verify(taskRunner).runNow(taskId);
    }

    /** Freeing the task here, as it was done before, would let it start again while it is still running. */
    @Test
    void stopTask_asksTheRunnerAndLeavesTheStateAlone() {
        var taskId = UUID.randomUUID();
        when(taskRepository.existsById(taskId)).thenReturn(true);

        taskService.stopTask(taskId);

        verify(taskRunner).requestStop(taskId);
        verify(taskRepository, never()).save(any());
    }

    @Test
    void stopTask_notFound_throwsException() {
        var taskId = UUID.randomUUID();
        when(taskRepository.existsById(taskId)).thenReturn(false);

        assertThrows(NotFoundException.class, () -> taskService.stopTask(taskId));
    }

    private ScheduledTaskEntity createTask(UUID id, String type) {
        var task = new ScheduledTaskEntity();
        task.setId(id);
        task.setName("Test " + type);
        task.setType(type);
        task.setEnabled(true);
        task.setCurrentState("WAITING");
        task.setCreatedAt(Instant.now());
        return task;
    }
}
