package de.bsnsoft.megarepo.rest.dto.security;

import java.time.Instant;
import java.util.List;

/**
 * Who has done something lately that their roles do not allow.
 *
 * @param since the start of the period that was looked at
 * @param coveredSince the oldest entry of the audit log, {@code null} if it covers the period
 */
public record RepositoryPermissionPreviewXO(Instant since, Instant coveredSince, List<LossXO> losses) {

    /**
     * @param guest whether this is anonymous access rather than an account
     * @param permission what the roles lack: {@code read}, {@code add}, {@code edit}, {@code delete}
     * @param certain {@code false} for uploads that may still be possible, because the roles have
     *     one of {@code add} and {@code edit}
     */
    public record LossXO(
            String userId,
            boolean guest,
            String repository,
            String format,
            String permission,
            long requests,
            Instant lastAt,
            boolean certain) {}
}
