package de.bsnsoft.megarepo.rest.dto.task;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** @param cronExpression {@code null} for a task that only runs when somebody starts it */
public record UpdateTaskRequest(
        @NotBlank(message = "Task name is required") @Size(max = 200) String name,
        @Size(max = 100) String cronExpression,
        boolean enabled) {}
