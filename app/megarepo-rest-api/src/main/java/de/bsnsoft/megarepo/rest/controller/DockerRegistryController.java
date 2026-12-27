package de.bsnsoft.megarepo.rest.controller;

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

    public DockerRegistryController(
            @Value("${megarepo.docker.default-repository:docker-hosted}") String defaultRepository) {
        this.defaultRepository = defaultRepository;
    }

    /** @param defaultRepository the repository behind {@code /v2/}; it need not exist */
    public record DockerRegistryXO(String defaultRepository) {}

    @GetMapping
    public DockerRegistryXO get() {
        return new DockerRegistryXO(defaultRepository);
    }
}
