package de.bsnsoft.megarepo.rest.dto.cleanup;

import java.util.List;
import java.util.Map;

/**
 * @param repositories     the repositories the policy applies to; without any it deletes nothing
 * @param unknownCriteria  criteria this version cannot apply; with one of them the policy deletes nothing
 */
public record CleanupPolicyXO(
        String name,
        String format,
        String notes,
        Map<String, Object> criteria,
        List<String> repositories,
        List<String> unknownCriteria) {}
