package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

@Service
public class MetricsService {

    private final BlobStoreManager blobStoreManager;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final ComponentJpaRepository componentJpaRepository;
    private final AssetJpaRepository assetJpaRepository;
    private final AuditLogJpaRepository auditLogJpaRepository;

    public MetricsService(
            BlobStoreManager blobStoreManager,
            RepositoryJpaRepository repositoryJpaRepository,
            ComponentJpaRepository componentJpaRepository,
            AssetJpaRepository assetJpaRepository,
            AuditLogJpaRepository auditLogJpaRepository) {
        this.blobStoreManager = blobStoreManager;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.componentJpaRepository = componentJpaRepository;
        this.assetJpaRepository = assetJpaRepository;
        this.auditLogJpaRepository = auditLogJpaRepository;
    }

    public SystemMetrics getSystemMetrics() {
        var blobStores = blobStoreManager.list().stream()
                .map(store -> new BlobStoreMetric(
                        store.getName(),
                        store.getType().name(),
                        assetJpaRepository.countByBlobStoreName(store.getName()),
                        assetJpaRepository.sumSizeByBlobStoreName(store.getName()),
                        store.availableSpace().orElse(null)))
                .toList();

        long totalBlobSize = blobStores.stream().mapToLong(BlobStoreMetric::totalSizeBytes).sum();
        return systemMetrics(blobStores, repositoryJpaRepository.findAll(), totalBlobSize);
    }

    /**
     * The same for some of the repositories, as if there were no others. Without blob stores:
     * they usually have the name of the repository that uses them.
     */
    public SystemMetrics getRepositoryMetrics(Predicate<RepositoryEntity> included) {
        var repos = repositoryJpaRepository.findAll().stream().filter(included).toList();
        long totalSize = repos.stream()
                .map(repo -> assetJpaRepository.sumSizeByRepositoryId(repo.getId()))
                .filter(Objects::nonNull)
                .mapToLong(Long::longValue)
                .sum();
        return systemMetrics(List.of(), repos, totalSize);
    }

    private SystemMetrics systemMetrics(List<BlobStoreMetric> blobStores, List<RepositoryEntity> repos, long totalSize) {
        var repositoryMetrics = repos.stream()
                .map(repo -> new RepositoryMetric(
                        repo.getName(),
                        repo.getFormat(),
                        repo.getType(),
                        componentJpaRepository.countByRepositoryId(repo.getId()),
                        assetJpaRepository.countByRepositoryId(repo.getId())))
                .toList();

        long totalComponents = repositoryMetrics.stream().mapToLong(RepositoryMetric::componentCount).sum();
        long totalAssets = repositoryMetrics.stream().mapToLong(RepositoryMetric::assetCount).sum();

        var totals = new TotalMetrics(repos.size(), totalComponents, totalAssets, totalSize);

        return new SystemMetrics(blobStores, repositoryMetrics, totals);
    }

    public ThroughputMetrics getThroughputMetrics(Duration window) {
        Instant since = Instant.now().minus(window);
        double minutes = window.toSeconds() / 60.0;

        long downloads = auditLogJpaRepository.countByActionAndTimestampAfter("DOWNLOAD", since);
        long uploads = auditLogJpaRepository.countByActionAndTimestampAfter("UPLOAD", since);
        long proxyFetches = auditLogJpaRepository.countByActionAndTimestampAfter("PROXY_FETCH", since);
        long cacheHits = auditLogJpaRepository.countByActionAndTimestampAfter("CACHE_HIT", since);

        long bytesDownloaded = auditLogJpaRepository.sumSizeByActionAndTimestampAfter("DOWNLOAD", since);
        long bytesUploaded = auditLogJpaRepository.sumSizeByActionAndTimestampAfter("UPLOAD", since);

        double cacheHitRatio = 0.0;
        long totalCacheRequests = cacheHits + proxyFetches;
        if (totalCacheRequests > 0) {
            cacheHitRatio = (double) cacheHits / totalCacheRequests;
        }

        return new ThroughputMetrics(
                downloads / minutes,
                uploads / minutes,
                proxyFetches / minutes,
                bytesDownloaded,
                bytesUploaded,
                cacheHitRatio);
    }
}
