package de.bsnsoft.megarepo.rest.dto.routing;

import java.time.Instant;
import java.util.List;

/** @param repositories the proxy repositories that use the rule. Without any, it has no effect */
public record RoutingRuleXO(
        String name,
        String description,
        String mode,
        List<String> matchers,
        Instant createdAt,
        List<String> repositories) {}
