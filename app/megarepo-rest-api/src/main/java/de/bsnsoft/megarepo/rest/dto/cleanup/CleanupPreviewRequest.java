package de.bsnsoft.megarepo.rest.dto.cleanup;

import jakarta.validation.constraints.NotNull;

import java.util.Map;

/** Criteria as in {@link CreateCleanupPolicyRequest}, to see what they would delete before saving them. */
public record CleanupPreviewRequest(@NotNull Map<String, Object> criteria) {}
