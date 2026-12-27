package de.bsnsoft.megarepo.repository.proxy;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * How long the current request waits for an upstream to start answering.
 *
 * <p>Usually as long as the configured timeouts allow. A group that still has other
 * members to ask should not: an upstream that accepts connections and then says
 * nothing would hold up an artifact that lies in the next member, for longer than
 * pip or Gradle wait for MegaRepo. So the group asks with limited patience, and comes
 * back to the slow upstream, with all the time it needs, only if nobody else has the
 * artifact.
 *
 * <p>Bound to the thread, because the format handlers between the group and the
 * fetch have no part in this.
 */
public final class UpstreamPatience {

    private static final ThreadLocal<UpstreamPatience> CURRENT = new ThreadLocal<>();

    private final Duration limit;
    private boolean ranOut;

    private UpstreamPatience(Duration limit) {
        this.limit = limit;
    }

    /**
     * @param result what the request answered
     * @param ranOut whether it stopped waiting for an upstream that might still answer
     */
    public record Attempt<T>(T result, boolean ranOut) {}

    /** Runs a request that waits at most {@code limit} for an upstream to start answering. */
    public static <T> Attempt<T> limitedTo(Duration limit, Supplier<T> request) {
        var patience = new UpstreamPatience(limit);
        CURRENT.set(patience);
        try {
            T result = request.get();
            return new Attempt<>(result, patience.ranOut);
        } finally {
            CURRENT.remove();
        }
    }

    /** The limit of the current request, or empty if it waits as long as it takes. */
    public static Optional<Duration> limit() {
        return Optional.ofNullable(CURRENT.get()).map(patience -> patience.limit);
    }

    /** Whether the current request stopped waiting for an upstream. */
    public static boolean hasRunOut() {
        UpstreamPatience patience = CURRENT.get();
        return patience != null && patience.ranOut;
    }

    /** Notes that the current request stopped waiting. */
    public static void runOut() {
        UpstreamPatience patience = CURRENT.get();
        if (patience != null) {
            patience.ranOut = true;
        }
    }
}
