package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.repository.ComponentAssetFinder;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import de.bsnsoft.megarepo.rest.dto.common.PageResponse;
import de.bsnsoft.megarepo.rest.dto.component.ComponentXO;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/components")
public class ComponentController {

    private static final int PAGE_SIZE = 50;

    /**
     * The newest version of a component first. The id makes the order complete: with equal
     * names alone, a page could repeat components of the one before and leave others out.
     */
    private static final Sort ORDER = Sort.by(
            Sort.Order.asc("name"), Sort.Order.asc("namespace"), Sort.Order.desc("createdAt"), Sort.Order.asc("id"));

    private final ComponentJpaRepository componentJpaRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final RepositoryConfigService repositoryConfigService;
    private final GroupMemberResolver groupMemberResolver;
    private final AssetStore assetStore;
    private final ComponentAssetFinder componentAssetFinder;
    private final ComponentViews componentViews;
    private final RepositoryAccess repositoryAccess;
    private final AuditService auditService;

    public ComponentController(
            ComponentJpaRepository componentJpaRepository,
            RepositoryJpaRepository repositoryJpaRepository,
            RepositoryConfigService repositoryConfigService,
            GroupMemberResolver groupMemberResolver,
            AssetStore assetStore,
            ComponentAssetFinder componentAssetFinder,
            ComponentViews componentViews,
            RepositoryAccess repositoryAccess,
            AuditService auditService) {
        this.componentJpaRepository = componentJpaRepository;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.repositoryConfigService = repositoryConfigService;
        this.groupMemberResolver = groupMemberResolver;
        this.assetStore = assetStore;
        this.componentAssetFinder = componentAssetFinder;
        this.componentViews = componentViews;
        this.repositoryAccess = repositoryAccess;
        this.auditService = auditService;
    }

    @GetMapping
    public ResponseEntity<PageResponse<ComponentXO>> list(
            @RequestParam String repository,
            @RequestParam(required = false) String continuationToken,
            @RequestParam(required = false) String filter) {
        RepositoryEntity repo = repositoryJpaRepository
                .findByName(repository)
                .orElseThrow(() -> new ValidationException("Repository not found: " + repository));

        int page = decodePage(continuationToken);
        boolean hasFilter = filter != null && !filter.isBlank();

        if ("GROUP".equals(repo.getType())) {
            return listGroupComponents(repo, page, hasFilter ? filter.trim() : null);
        }

        var pageResult = hasFilter
                ? componentJpaRepository.findByRepositoryIdAndFilter(
                        repo.getId(), filter.trim(), PageRequest.of(page, PAGE_SIZE, ORDER))
                : componentJpaRepository.findByRepositoryId(
                        repo.getId(), PageRequest.of(page, PAGE_SIZE, ORDER));

        var items = pageResult.getContent().stream()
                .map(c -> componentViews.inList(c, repo))
                .toList();

        String nextToken = pageResult.hasNext() ? encodePage(page + 1) : null;
        return ResponseEntity.ok(new PageResponse<>(items, nextToken, pageResult.getTotalElements()));
    }

    private ResponseEntity<PageResponse<ComponentXO>> listGroupComponents(
            RepositoryEntity groupRepo, int page, String filter) {
        // The repositories the group delivers from, so that the list shows what can be downloaded.
        List<UUID> memberRepoIds = repositoryConfigService.getRepository(groupRepo.getName())
                .map(groupMemberResolver::resolveMembers)
                .orElse(List.of())
                .stream()
                .map(RepositoryConfig::id)
                .toList();

        if (memberRepoIds.isEmpty()) {
            return ResponseEntity.ok(new PageResponse<>(List.of(), null, 0L));
        }

        // Build a lookup map of repo ID -> repo entity for the member repos
        Map<UUID, RepositoryEntity> repoById = repositoryJpaRepository.findAllById(memberRepoIds).stream()
                .collect(Collectors.toMap(RepositoryEntity::getId, Function.identity()));

        var pageResult = filter != null
                ? componentJpaRepository.findByRepositoryIdInAndFilter(
                        memberRepoIds, filter, PageRequest.of(page, PAGE_SIZE, ORDER))
                : componentJpaRepository.findByRepositoryIdIn(
                        memberRepoIds, PageRequest.of(page, PAGE_SIZE, ORDER));

        // All of them, whoever may see the group may see what is in it. Members the caller has
        // no right to are not named; their content appears as that of the group.
        var visibility = repositoryAccess.visibility();
        var items = pageResult.getContent().stream()
                .map(c -> {
                    RepositoryEntity memberRepo = repoById.get(c.getRepositoryId());
                    return componentViews.inList(
                            c, memberRepo != null && visibility.names(memberRepo) ? memberRepo : groupRepo);
                })
                .toList();

        String nextToken = pageResult.hasNext() ? encodePage(page + 1) : null;
        return ResponseEntity.ok(new PageResponse<>(items, nextToken, pageResult.getTotalElements()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ComponentXO> get(@PathVariable UUID id) {
        var component = componentJpaRepository
                .findById(id)
                .orElseThrow(() -> new NotFoundException("Component not found: " + id));

        RepositoryEntity repo = repositoryJpaRepository
                .findById(component.getRepositoryId())
                .flatMap(repositoryAccess.visibility()::shownAs)
                .orElseThrow(() -> new NotFoundException("Repository not found for component: " + id));

        return ResponseEntity.ok(componentViews.withAllAssets(component, repo));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, HttpServletRequest request) {
        var component = componentJpaRepository
                .findById(id)
                .orElseThrow(() -> new NotFoundException("Component not found: " + id));
        // Without its tag an image would disappear from the component list only, and could still be
        // pulled. Its layers can belong to other tags as well: the garbage collection takes those.
        var unlinked = componentAssetFinder.unlinkedMainAsset(component).map(AssetEntity::getId);
        var files = componentAssetFinder.summary(component);
        if (!assetStore.deleteComponent(id, unlinked.stream().toList())) {
            throw new NotFoundException("Component not found: " + id);
        }
        repositoryJpaRepository.findById(component.getRepositoryId()).ifPresent(repo -> files.forEach(file ->
                auditService.logDelete(
                        RepositoryRouter.currentUser(request), repo.getName(), file.getPath(), repo.getFormat(),
                        RepositoryRouter.clientIp(request))));
        return ResponseEntity.noContent().build();
    }

    private int decodePage(String continuationToken) {
        if (continuationToken == null || continuationToken.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(new String(Base64.getDecoder().decode(continuationToken)));
        } catch (Exception e) {
            return 0;
        }
    }

    private String encodePage(int page) {
        return Base64.getEncoder().encodeToString(String.valueOf(page).getBytes());
    }
}
