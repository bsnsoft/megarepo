package de.bsnsoft.megarepo.app.metrics;

import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import de.bsnsoft.megarepo.repository.RepositorySizes;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Registers custom MegaRepo metrics with Micrometer for Prometheus scraping.
 *
 * <p>Gauges are polled lazily by the registry and reflect the state of the database. How much there
 * is in the repositories can be up to a minute old, see {@link RepositorySizes}.
 * The counters are kept in {@link RepositoryMetrics}.</p>
 */
@Component
public class MegaRepoMetrics {

    public MegaRepoMetrics(
            MeterRegistry registry,
            RepositoryJpaRepository repositoryJpaRepository,
            RepositorySizes sizes,
            UserJpaRepository userJpaRepository) {

        // Gauges — current state from the database
        registry.gauge("megarepo.repositories.count", repositoryJpaRepository, repo -> repo.count());

        registry.gauge("megarepo.components.count", sizes, all -> all.current().total().components());

        registry.gauge("megarepo.storage.bytes.total", sizes, all -> all.current().total().bytes());

        registry.gauge(
                "megarepo.users.active.count",
                userJpaRepository,
                repo -> repo.countByStatus("ACTIVE"));

        // Counters — incremented where the events happen
        RepositoryMetrics.register();
    }
}
