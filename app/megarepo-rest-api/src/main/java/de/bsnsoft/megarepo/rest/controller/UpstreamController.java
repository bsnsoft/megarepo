package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import de.bsnsoft.megarepo.repository.proxy.UpstreamHealth;
import de.bsnsoft.megarepo.rest.dto.system.UpstreamXO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;

/** The upstreams of the proxy repositories: whether they answer, and a way to find out now. */
@RestController
@RequestMapping("/api/v1/admin/upstreams")
public class UpstreamController {

    private final RepositoryConfigService repositoryConfigService;
    private final ProxyFetchService proxyFetchService;
    private final UpstreamAvailability upstreamAvailability;

    public UpstreamController(
            RepositoryConfigService repositoryConfigService,
            ProxyFetchService proxyFetchService,
            UpstreamAvailability upstreamAvailability) {
        this.repositoryConfigService = repositoryConfigService;
        this.proxyFetchService = proxyFetchService;
        this.upstreamAvailability = upstreamAvailability;
    }

    @GetMapping
    public List<UpstreamXO> list() {
        return repositoryConfigService.getAllRepositories().stream()
                .filter(repository -> repository.type() == RepositoryType.PROXY)
                .sorted(Comparator.comparing(RepositoryConfig::name))
                .map(this::toXO)
                .toList();
    }

    /** Sends one request to the upstream and returns the state after it. */
    @PostMapping("/{repository}/check")
    public UpstreamXO check(@PathVariable String repository) {
        RepositoryConfig config = repositoryConfigService
                .getRepository(repository)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + repository));
        if (config.type() != RepositoryType.PROXY) {
            throw new ValidationException("Only proxy repositories have an upstream");
        }
        proxyFetchService.checkUpstream(config);
        return toXO(config);
    }

    private UpstreamXO toXO(RepositoryConfig repository) {
        UpstreamHealth.Status status = upstreamAvailability.health().of(repository.id());
        String state = !status.isKnown() ? "UNKNOWN" : status.isFailing() ? "FAILING" : "OK";
        return new UpstreamXO(
                repository.name(),
                repository.format(),
                remoteUrl(repository),
                repository.online(),
                state,
                status.lastSuccess(),
                status.lastFailure(),
                status.isFailing() ? status.problem() : null);
    }

    /** Without the login somebody may have put into it; {@code null} if none is configured. */
    private String remoteUrl(RepositoryConfig repository) {
        try {
            return proxyFetchService.getRemoteUrl(repository);
        } catch (IllegalStateException e) {
            return null;
        }
    }
}
