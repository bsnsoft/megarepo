package de.bsnsoft.megarepo.app.metrics;

import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Registers custom MegaRepo metrics with Micrometer for Prometheus scraping.
 *
 * <p>Gauges are polled lazily by the registry and always reflect current DB state.
 * The counters are kept in {@link RepositoryMetrics}.</p>
 */
@Component
public class MegaRepoMetrics {

    public MegaRepoMetrics(
            MeterRegistry registry,
            RepositoryJpaRepository repositoryJpaRepository,
            ComponentJpaRepository componentJpaRepository,
            AssetJpaRepository assetJpaRepository,
            UserJpaRepository userJpaRepository) {

        // Gauges — current state from the database
        registry.gauge("megarepo.repositories.count", repositoryJpaRepository, repo -> repo.count());

        registry.gauge("megarepo.components.count", componentJpaRepository, repo -> repo.count());

        registry.gauge(
                "megarepo.storage.bytes.total", assetJpaRepository, repo -> repo.sumTotalSize());

        registry.gauge(
                "megarepo.users.active.count",
                userJpaRepository,
                repo -> repo.countByStatus("ACTIVE"));

        // Counters — incremented where the events happen
        RepositoryMetrics.register();
    }
}
