package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.rest.dto.common.PageResponse;
import de.bsnsoft.megarepo.rest.dto.component.ComponentXO;
import de.bsnsoft.megarepo.search.SearchQuery;
import de.bsnsoft.megarepo.search.SearchService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/search")
public class SearchController {

    private static final int PAGE_SIZE = 50;

    private final SearchService searchService;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final GroupMemberJpaRepository groupMemberJpaRepository;
    private final ComponentViews componentViews;

    public SearchController(
            SearchService searchService,
            RepositoryJpaRepository repositoryJpaRepository,
            GroupMemberJpaRepository groupMemberJpaRepository,
            ComponentViews componentViews) {
        this.searchService = searchService;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.groupMemberJpaRepository = groupMemberJpaRepository;
        this.componentViews = componentViews;
    }

    /**
     * @param q          words that all have to occur in the group, the name or the version;
     *                   coordinates such as {@code com.example:library:1.0} work as well
     * @param repository only this repository, or the members of this group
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

        List<UUID> repositoryIds = repository == null || repository.isBlank() ? null : idsOf(repository);
        var result = searchService.searchComponents(new SearchQuery(
                q, repositoryIds, format, group, name, version, PAGE_SIZE, continuationToken));

        Map<UUID, RepositoryEntity> repositories = repositoryJpaRepository
                .findAllById(result.items().stream().map(c -> c.getRepositoryId()).distinct().toList())
                .stream()
                .collect(Collectors.toMap(RepositoryEntity::getId, Function.identity()));
        List<ComponentXO> items = result.items().stream()
                // Its repository can have been deleted since the search
                .filter(component -> repositories.containsKey(component.getRepositoryId()))
                .map(component -> componentViews.inList(component, repositories.get(component.getRepositoryId())))
                .toList();
        return ResponseEntity.ok(new PageResponse<>(items, result.continuationToken(), result.totalCount()));
    }

    private List<UUID> idsOf(String repositoryName) {
        return repositoryJpaRepository
                .findByName(repositoryName)
                .map(repository -> "GROUP".equalsIgnoreCase(repository.getType())
                        ? groupMemberJpaRepository.findByGroupRepoIdOrderBySortOrder(repository.getId()).stream()
                                .map(GroupMemberEntity::getMemberRepoId)
                                .toList()
                        : List.of(repository.getId()))
                .orElse(List.of());
    }
}
