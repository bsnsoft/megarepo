package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which repository Docker clients reach. They always ask for {@code /v2/} at the root of a
 * host, so unlike for the other formats the address does not follow from the name.
 *
 * @see DockerV2Controller
 */
@RestController
@RequestMapping("/api/v1/docker/registry")
public class DockerRegistryController {

    private final String defaultRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final RepositoryAccess repositoryAccess;

    public DockerRegistryController(
            @Value("${megarepo.docker.default-repository:docker-hosted}") String defaultRepository,
            RepositoryJpaRepository repositoryJpaRepository,
            RepositoryAccess repositoryAccess) {
        this.defaultRepository = defaultRepository;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.repositoryAccess = repositoryAccess;
    }

    /**
     * @param defaultRepository the repository behind {@code /v2/}; it need not exist.
     *                          {@code null} if it exists and the caller may not see it
     */
    public record DockerRegistryXO(String defaultRepository) {}

    @GetMapping
    public DockerRegistryXO get() {
        boolean hidden = repositoryJpaRepository.findByName(defaultRepository)
                .filter(repository -> !repositoryAccess.visibility().names(repository))
                .isPresent();
        return new DockerRegistryXO(hidden ? null : defaultRepository);
    }
}
