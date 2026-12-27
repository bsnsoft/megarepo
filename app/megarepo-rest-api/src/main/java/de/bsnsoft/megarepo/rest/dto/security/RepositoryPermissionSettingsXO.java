package de.bsnsoft.megarepo.rest.dto.security;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;

/**
 * The switch for permissions per repository. Only {@code enforced} is read from a request.
 *
 * @param updatedBy {@code null} if nobody has changed it since the installation
 */
public record RepositoryPermissionSettingsXO(@NotNull Boolean enforced, Instant updatedAt, String updatedBy) {}
