package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.NegativeCacheJpaRepository;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class CacheService {

    private static final Logger log = LoggerFactory.getLogger(CacheService.class);

    /** A proxy can have more files than there is memory for their entries. */
    private static final int BATCH = 1_000;

    private final AssetJpaRepository assetRepository;
    private final NegativeCacheJpaRepository negativeCacheRepository;
    private final AssetStore assetStore;

    public CacheService(
            AssetJpaRepository assetRepository,
            NegativeCacheJpaRepository negativeCacheRepository,
            AssetStore assetStore) {
        this.assetRepository = assetRepository;
        this.negativeCacheRepository = negativeCacheRepository;
        this.assetStore = assetStore;
    }

    public CacheInfo getCacheInfo(RepositoryConfig repo) {
        long cachedArtifacts = assetRepository.countByRepositoryId(repo.id());
        Long totalSize = assetRepository.sumSizeByRepositoryId(repo.id());
        long totalSizeBytes = totalSize != null ? totalSize : 0L;
        long negativeCacheEntries = negativeCacheRepository.countByRepositoryId(repo.id());
        Instant oldestEntry = assetRepository.findOldestCreatedAtByRepositoryId(repo.id());
        Instant newestEntry = assetRepository.findNewestCreatedAtByRepositoryId(repo.id());

        return new CacheInfo(
                repo.name(), cachedArtifacts, totalSizeBytes, negativeCacheEntries, oldestEntry, newestEntry);
    }

    public Page<AssetEntity> getCachedAssets(UUID repoId, Pageable pageable) {
        return assetRepository.findByRepositoryId(repoId, pageable);
    }

    public boolean invalidateAsset(RepositoryConfig repo, String path) {
        boolean existed = assetStore.delete(repo.id(), path);
        if (existed) {
            log.info("Invalidated cached asset for repo={} path={}", repo.name(), path);
        }
        return existed;
    }

    public int invalidateAll(RepositoryConfig repo) {
        int count = assetStore.deleteAll(repo.id());
        negativeCacheRepository.deleteByRepositoryId(repo.id());
        log.info("Invalidated all {} cached assets and negative cache entries for repo={}", count, repo.name());
        return count;
    }

    public int invalidateByPattern(RepositoryConfig repo, String patternStr) {
        Pattern pattern = Pattern.compile(patternStr);
        List<UUID> matching = new ArrayList<>();
        List<AssetEntity> assets = assetRepository.findByRepositoryIdOrderByPath(repo.id(), Limit.of(BATCH));
        while (!assets.isEmpty()) {
            assets.stream()
                    .filter(asset -> pattern.matcher(asset.getPath()).matches())
                    .map(AssetEntity::getId)
                    .forEach(matching::add);
            assets = assetRepository.findNextByPath(repo.id(), assets.getLast().getPath(), Limit.of(BATCH));
        }
        int count = assetStore.deleteAll(matching);
        log.info("Invalidated {} cached assets matching pattern '{}' for repo={}", count, patternStr, repo.name());
        return count;
    }

    public record CacheInfo(
            String repository,
            long cachedArtifacts,
            long totalSizeBytes,
            long negativeCacheEntries,
            Instant oldestEntry,
            Instant newestEntry) {}
}
