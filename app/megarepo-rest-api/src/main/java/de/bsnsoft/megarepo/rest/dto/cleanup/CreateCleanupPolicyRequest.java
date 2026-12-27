package de.bsnsoft.megarepo.rest.dto.cleanup;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Map;

/**
 * @param repositories the names of the repositories the policy applies to. A client that does
 *                     not know the field leaves it out, and the repositories stay as they are
 */
public record CreateCleanupPolicyRequest(
        @NotBlank @Size(min = 2, max = 100) String name,
        @Size(max = 50) String format,
        @Size(max = 500) String notes,
        @NotNull Map<String, Object> criteria,
        List<String> repositories) {}
