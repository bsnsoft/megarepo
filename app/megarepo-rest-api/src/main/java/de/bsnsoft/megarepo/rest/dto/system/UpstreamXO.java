package de.bsnsoft.megarepo.rest.dto.system;

import java.time.Instant;

/**
 * Whether the upstream of a proxy repository answers.
 *
 * @param state       {@code OK}, {@code FAILING}, or {@code UNKNOWN} if nobody has asked the
 *                    upstream since this instance was started
 * @param lastSuccess the last usable answer since then
 * @param lastFailure the last request without one
 * @param problem     what is wrong, only while the state is {@code FAILING}
 */
public record UpstreamXO(
        String repository,
        String format,
        String remoteUrl,
        boolean online,
        String state,
        Instant lastSuccess,
        Instant lastFailure,
        String problem) {}
