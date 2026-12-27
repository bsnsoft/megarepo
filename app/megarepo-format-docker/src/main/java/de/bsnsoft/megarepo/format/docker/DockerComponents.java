package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** The entry of an image in the search and in the component list. */
@Component
public class DockerComponents {

    private final ComponentJpaRepository componentRepository;
    private final DockerCoordinateExtractor coordinateExtractor;

    public DockerComponents(
            ComponentJpaRepository componentRepository, DockerCoordinateExtractor coordinateExtractor) {
        this.componentRepository = componentRepository;
        this.coordinateExtractor = coordinateExtractor;
    }

    /** Creates the component for the manifest at this path, unless it exists. */
    void register(RepositoryConfig repo, String manifestPath) {
        coordinateExtractor.extractFromPath(manifestPath).ifPresent(coords -> findOrCreate(repo, coords));
    }

    private ComponentEntity findOrCreate(RepositoryConfig repo, ComponentCoordinates coords) {
        return componentRepository
                .findByRepositoryIdAndNamespaceAndNameAndVersion(
                        repo.id(), coords.namespace(), coords.name(), coords.version())
                .orElseGet(() -> {
                    try {
                        var component = new ComponentEntity();
                        component.setRepositoryId(repo.id());
                        component.setFormat("docker");
                        component.setNamespace(coords.namespace());
                        component.setName(coords.name());
                        component.setVersion(coords.version());
                        Instant now = Instant.now();
                        component.setCreatedAt(now);
                        component.setUpdatedAt(now);
                        return componentRepository.save(component);
                    } catch (DataIntegrityViolationException e) {
                        return componentRepository
                                .findByRepositoryIdAndNamespaceAndNameAndVersion(
                                        repo.id(), coords.namespace(), coords.name(), coords.version())
                                .orElseThrow(() -> e);
                    }
                });
    }
}
