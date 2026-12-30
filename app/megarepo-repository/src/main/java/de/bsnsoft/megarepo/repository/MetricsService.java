package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

@Service
public class MetricsService {

    private final BlobStoreManager blobStoreManager;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final RepositorySizes sizes;
    private final AuditLogJpaRepository auditLogJpaRepository;

    public MetricsService(
            BlobStoreManager blobStoreManager,
            RepositoryJpaRepository repositoryJpaRepository,
            RepositorySizes sizes,
            AuditLogJpaRepository auditLogJpaRepository) {
        this.blobStoreManager = blobStoreManager;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.sizes = sizes;
        this.auditLogJpaRepository = auditLogJpaRepository;
    }

    public SystemMetrics getSystemMetrics() {
        var repos = repositoryJpaRepository.findAll();
        var current = sizes.current();
        var blobStores = blobStoreManager.list().stream()
                .map(store -> {
                    var size = current.of(repos.stream()
                            .filter(repo -> store.getName().equals(repo.getBlobStoreName()))
                            .map(RepositoryEntity::getId)
                            .toList());
                    return new BlobStoreMetric(store.getName(), store.getType().name(), size.assets(), size.bytes(),
                            store.availableSpace().orElse(null));
                })
                .toList();
        return systemMetrics(blobStores, repos, current);
    }

    /**
     * The same for some of the repositories, as if there were no others. Without blob stores:
     * they usually have the name of the repository that uses them.
     */
    public SystemMetrics getRepositoryMetrics(Predicate<RepositoryEntity> included) {
        return systemMetrics(
                List.of(), repositoryJpaRepository.findAll().stream().filter(included).toList(), sizes.current());
    }

    private static SystemMetrics systemMetrics(
            List<BlobStoreMetric> blobStores, List<RepositoryEntity> repos, RepositorySizes.Sizes current) {
        var repositoryMetrics = repos.stream()
                .map(repo -> {
                    var size = current.of(repo.getId());
                    return new RepositoryMetric(
                            repo.getName(), repo.getFormat(), repo.getType(), size.components(), size.assets());
                })
                .toList();
        var total = current.of(repos.stream().map(RepositoryEntity::getId).toList());
        return new SystemMetrics(blobStores, repositoryMetrics,
                new TotalMetrics(repos.size(), total.components(), total.assets(), total.bytes()));
    }

    public ThroughputMetrics getThroughputMetrics(Duration window) {
        Instant since = Instant.now().minus(window);
        double minutes = window.toSeconds() / 60.0;

        long downloads = auditLogJpaRepository.countByActionAndTimestampAfter("DOWNLOAD", since);
        long uploads = auditLogJpaRepository.countByActionAndTimestampAfter("UPLOAD", since);
        long proxyFetches = auditLogJpaRepository.countByActionAndTimestampAfter("PROXY_FETCH", since);

        long bytesDownloaded = auditLogJpaRepository.sumSizeByActionAndTimestampAfter("DOWNLOAD", since);
        long bytesUploaded = auditLogJpaRepository.sumSizeByActionAndTimestampAfter("UPLOAD", since);

        return new ThroughputMetrics(
                downloads / minutes,
                uploads / minutes,
                proxyFetches / minutes,
                bytesDownloaded,
                bytesUploaded);
    }
}
