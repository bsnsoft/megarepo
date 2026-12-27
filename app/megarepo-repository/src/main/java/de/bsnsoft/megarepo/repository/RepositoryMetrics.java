package de.bsnsoft.megarepo.repository;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;

/**
 * The counters for monitoring that are described in {@code docs/monitoring.md}.
 *
 * <p>Static, on Micrometer's global registry, which Spring Boot connects to the one behind
 * {@code /actuator/prometheus}: what they count happens in the router, the proxy and every
 * format handler, and none of these needs to be handed a collaborator for it.
 */
public final class RepositoryMetrics {

    private static final Counter DOWNLOADS =
            counter("megarepo.artifacts.downloads", "Files sent to clients");
    private static final Counter UPLOADS =
            counter("megarepo.artifacts.uploads", "Files received from clients");
    private static final Counter CACHE_HITS =
            counter("megarepo.proxy.cache.hits", "Proxy requests answered from the cache");
    private static final Counter CACHE_MISSES =
            counter("megarepo.proxy.cache.misses", "Files fetched from an upstream repository");

    private RepositoryMetrics() {}

    /** Makes the counters appear, at 0, before there is anything to count. */
    public static void register() {
        // Loading the class has done it.
    }

    public static void countDownload() {
        DOWNLOADS.increment();
    }

    public static void countUpload() {
        UPLOADS.increment();
    }

    /** The cached copy was used without asking the upstream repository. */
    public static void countCacheHit() {
        CACHE_HITS.increment();
    }

    /** A file had to be fetched, because it was not cached or had expired. */
    public static void countCacheMiss() {
        CACHE_MISSES.increment();
    }

    private static Counter counter(String name, String description) {
        return Counter.builder(name).description(description).register(Metrics.globalRegistry);
    }
}
