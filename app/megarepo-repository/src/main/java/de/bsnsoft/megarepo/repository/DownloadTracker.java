package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Keeps {@code assets.last_downloaded} up to date without making downloads wait for it.
 *
 * <p>The column serves the cleanup policies, which count in days, so one write per asset
 * and day is enough. All other downloads cost nothing.
 */
@Component
public class DownloadTracker {

    /** By how much the real last download may be later than the date in the database. */
    public static final Duration RESOLUTION = Duration.ofDays(1);

    private static final int QUEUE_CAPACITY = 10_000;

    private final WriteBehindQueue<UUID> queue;

    public DownloadTracker(AssetJpaRepository assetJpaRepository) {
        this.queue = new WriteBehindQueue<>("last-downloaded", QUEUE_CAPACITY, assetJpaRepository::markDownloaded);
    }

    /** @param asset the asset as the download has just read it */
    public void recordDownload(AssetEntity asset) {
        Instant last = asset.getLastDownloaded();
        Instant now = Instant.now();
        if (last == null || last.isBefore(now.minus(RESOLUTION)) || last.isAfter(now.plus(RESOLUTION))) {
            queue.add(asset.getId());
        }
    }

    @PreDestroy
    void close() {
        queue.close();
    }
}
