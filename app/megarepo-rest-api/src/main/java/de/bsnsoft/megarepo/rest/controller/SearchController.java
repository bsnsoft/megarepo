package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import de.bsnsoft.megarepo.rest.dto.common.PageResponse;
import de.bsnsoft.megarepo.rest.dto.component.ComponentXO;
import de.bsnsoft.megarepo.search.SearchQuery;
import de.bsnsoft.megarepo.search.SearchService;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {

    private static final int PAGE_SIZE = 50;

    private final SearchService searchService;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final RepositoryConfigService repositoryConfigService;
    private final GroupMemberResolver groupMemberResolver;
    private final ComponentViews componentViews;
    private final RepositoryAccess repositoryAccess;

    public SearchController(
            SearchService searchService,
            RepositoryJpaRepository repositoryJpaRepository,
            RepositoryConfigService repositoryConfigService,
            GroupMemberResolver groupMemberResolver,
            ComponentViews componentViews,
            RepositoryAccess repositoryAccess) {
        this.searchService = searchService;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.repositoryConfigService = repositoryConfigService;
        this.groupMemberResolver = groupMemberResolver;
        this.componentViews = componentViews;
        this.repositoryAccess = repositoryAccess;
    }

    /**
     * @param q          words that all have to occur in the group, the name or the version;
     *                   coordinates such as {@code com.example:library:1.0} work as well
     * @param repository only this repository, or what this group delivers
     * @param group      exactly this group id, npm scope or image namespace
     * @param name       exactly this name
     * @param version    exactly this version
     */
    @GetMapping
    public ResponseEntity<PageResponse<ComponentXO>> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String repository,
            @RequestParam(required = false) String format,
            @RequestParam(required = false) String group,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String continuationToken) {

        // Part of the query, so that hits the caller may not see are neither counted nor take the
        // place of hits they may.
        Map<UUID, RepositoryEntity> shownAs =
                repository == null || repository.isBlank() ? everything() : within(repository);
        var result = searchService.searchComponents(new SearchQuery(
                q, List.copyOf(shownAs.keySet()), format, group, name, version, PAGE_SIZE, continuationToken));

        List<ComponentXO> items = result.items().stream()
                .map(component -> componentViews.inList(component, shownAs.get(component.getRepositoryId())))
                .toList();
        return ResponseEntity.ok(new PageResponse<>(items, result.continuationToken(), result.totalCount()));
    }

    /** The repositories the caller may see, each with the one its content is shown as. */
    private Map<UUID, RepositoryEntity> everything() {
        var visibility = repositoryAccess.visibility();
        Map<UUID, RepositoryEntity> shownAs = new HashMap<>();
        repositoryJpaRepository.findAll().forEach(repository ->
                visibility.shownAs(repository).ifPresent(shown -> shownAs.put(repository.getId(), shown)));
        return shownAs;
    }

    /** One repository, or the members of a group. Whoever may see the group may see what is in it. */
    private Map<UUID, RepositoryEntity> within(String name) {
        var visibility = repositoryAccess.visibility();
        RepositoryEntity repository = repositoryJpaRepository.findByName(name).orElse(null);
        RepositoryEntity shown = repository == null ? null : visibility.shownAs(repository).orElse(null);
        if (shown == null) {
            return Map.of();
        }
        if (!"GROUP".equalsIgnoreCase(repository.getType())) {
            return Map.of(repository.getId(), shown);
        }
        List<UUID> members = repositoryConfigService.getRepository(name)
                .map(groupMemberResolver::resolveMembers)
                .orElse(List.of())
                .stream()
                .map(RepositoryConfig::id)
                .toList();
        Map<UUID, RepositoryEntity> shownAs = new HashMap<>();
        repositoryJpaRepository.findAllById(members).forEach(member ->
                shownAs.put(member.getId(), visibility.names(member) ? member : shown));
        return shownAs;
    }
}
