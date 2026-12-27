package de.bsnsoft.megarepo.tasks;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Configuration of the task framework, under {@code megarepo.tasks}.
 *
 * @param leaseDuration how long a task stays locked after the last sign of life of the
 *     instance running it. A running instance extends the lease long before it ends, so
 *     this does not limit how long a task may take; it is how long a task waits after a
 *     crash before it can run again.
 */
@ConfigurationProperties(prefix = "megarepo.tasks")
public record TaskProperties(@DefaultValue("5m") Duration leaseDuration) {

    /** Below this, a slow database or a long garbage collection looks like a crash. */
    private static final Duration SHORTEST_LEASE = Duration.ofSeconds(10);

    public TaskProperties {
        if (leaseDuration.compareTo(SHORTEST_LEASE) < 0) {
            throw new IllegalArgumentException(
                    "megarepo.tasks.lease-duration must be at least " + SHORTEST_LEASE + ", not " + leaseDuration);
        }
    }
}
