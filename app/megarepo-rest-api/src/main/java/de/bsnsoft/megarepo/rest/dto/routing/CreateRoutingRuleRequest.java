package de.bsnsoft.megarepo.rest.dto.routing;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateRoutingRuleRequest(
        @NotBlank @Size(max = 200) String name,
        String description,
        @NotBlank String mode,
        @NotNull @Size(max = 100) List<String> matchers) {}
