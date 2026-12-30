package de.bsnsoft.megarepo.repository;

/**
 * What has happened lately, according to the audit log. How well the caches of the proxies work is
 * not in there: see the counters in {@link RepositoryMetrics}.
 */
public record ThroughputMetrics(
        double downloadsPerMinute,
        double uploadsPerMinute,
        double proxyFetchesPerMinute,
        long bytesDownloaded,
        long bytesUploaded) {}
