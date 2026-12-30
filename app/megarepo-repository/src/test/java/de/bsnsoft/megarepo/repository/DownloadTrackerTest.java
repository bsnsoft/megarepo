package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class DownloadTrackerTest {

    private final AssetJpaRepository assets = mock(AssetJpaRepository.class);
    private final DownloadTracker tracker = new DownloadTracker(assets);

    @Test
    void firstDownloadOfTheDayIsRecorded_withoutSavingTheAsset() {
        var asset = asset(Instant.now().minus(25, ChronoUnit.HOURS));

        tracker.recordDownload(asset);
        tracker.close();

        verify(assets).markDownloaded(List.of(asset.getId()));
        verify(assets, never()).save(any());
    }

    @Test
    void neverDownloadedBefore() {
        var asset = asset(null);

        tracker.recordDownload(asset);
        tracker.close();

        verify(assets).markDownloaded(List.of(asset.getId()));
    }

    @Test
    void furtherDownloadsOfTheDayDoNotReachTheDatabase() {
        tracker.recordDownload(asset(Instant.now().minus(23, ChronoUnit.HOURS)));
        tracker.close();

        verify(assets, never()).markDownloaded(any());
    }

    @Test
    void aDateSetByAClockThatWasAheadIsCorrected() {
        var asset = asset(Instant.now().plus(40, ChronoUnit.DAYS));

        tracker.recordDownload(asset);
        tracker.close();

        verify(assets).markDownloaded(List.of(asset.getId()));
    }

    private static AssetEntity asset(Instant lastDownloaded) {
        var asset = new AssetEntity();
        asset.setId(UUID.randomUUID());
        asset.setLastDownloaded(lastDownloaded);
        return asset;
    }
}
