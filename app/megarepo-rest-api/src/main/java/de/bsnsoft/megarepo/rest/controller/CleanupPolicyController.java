package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.CleanupPolicyJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.rest.dto.cleanup.CleanupPolicyXO;
import de.bsnsoft.megarepo.rest.dto.cleanup.CleanupPreviewRequest;
import de.bsnsoft.megarepo.rest.dto.cleanup.CleanupPreviewResponse;
import de.bsnsoft.megarepo.rest.dto.cleanup.CreateCleanupPolicyRequest;
import de.bsnsoft.megarepo.rest.dto.component.AssetXO;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupAssignments;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupPolicyEvaluator;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupSelection;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

@RestController
@RequestMapping("/api/v1/cleanup-policies")
public class CleanupPolicyController {

    private static final int PREVIEW_MAX_LISTED = 1000;

    private final CleanupPolicyJpaRepository cleanupPolicyRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final CleanupSelection selection;
    private final CleanupAssignments assignments;

    public CleanupPolicyController(
            CleanupPolicyJpaRepository cleanupPolicyRepository,
            RepositoryJpaRepository repositoryJpaRepository,
            CleanupSelection selection,
            CleanupAssignments assignments) {
        this.cleanupPolicyRepository = cleanupPolicyRepository;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.selection = selection;
        this.assignments = assignments;
    }

    @GetMapping
    public ResponseEntity<List<CleanupPolicyXO>> list() {
        var policies = cleanupPolicyRepository.findAll().stream()
                .map(this::toXO)
                .toList();
        return ResponseEntity.ok(policies);
    }

    @GetMapping("/{name}")
    public ResponseEntity<CleanupPolicyXO> get(@PathVariable String name) {
        var entity = cleanupPolicyRepository
                .findById(name)
                .orElseThrow(() -> new NotFoundException("Cleanup policy not found: " + name));
        return ResponseEntity.ok(toXO(entity));
    }

    @PostMapping
    public ResponseEntity<CleanupPolicyXO> create(@Valid @RequestBody CreateCleanupPolicyRequest request) {
        if (cleanupPolicyRepository.existsById(request.name())) {
            throw new ValidationException("Cleanup policy already exists: " + request.name());
        }
        requireValidPattern(request.criteria());
        var repositoryIds = repositoryIds(request);

        var entity = new CleanupPolicyEntity();
        entity.setName(request.name());
        entity.setFormat(request.format());
        entity.setNotes(request.notes());
        entity.setCriteria(request.criteria());
        entity.setCreatedAt(Instant.now());

        var saved = cleanupPolicyRepository.saveAndFlush(entity);
        repositoryIds.ifPresent(ids -> assignments.replace(saved.getName(), ids));
        return ResponseEntity.created(URI.create("/api/v1/cleanup-policies/" + saved.getName()))
                .body(toXO(saved));
    }

    @PutMapping("/{name}")
    public ResponseEntity<CleanupPolicyXO> update(
            @PathVariable String name, @Valid @RequestBody CreateCleanupPolicyRequest request) {
        var entity = cleanupPolicyRepository
                .findById(name)
                .orElseThrow(() -> new NotFoundException("Cleanup policy not found: " + name));
        requireValidPattern(request.criteria());
        var repositoryIds = repositoryIds(request);
        if (repositoryIds.isEmpty() && !Objects.equals(request.format(), entity.getFormat())) {
            // It keeps its repositories, so they have to fit as if the request had named them.
            assignments.repositoryNames(name).forEach(repository ->
                    repositoryJpaRepository.findByName(repository).ifPresent(assigned -> requireFormat(request, assigned)));
        }

        entity.setFormat(request.format());
        entity.setNotes(request.notes());
        entity.setCriteria(request.criteria());

        var saved = cleanupPolicyRepository.saveAndFlush(entity);
        repositoryIds.ifPresent(ids -> assignments.replace(name, ids));
        return ResponseEntity.ok(toXO(saved));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<Void> delete(@PathVariable String name) {
        if (!cleanupPolicyRepository.existsById(name)) {
            throw new NotFoundException("Cleanup policy not found: " + name);
        }
        cleanupPolicyRepository.deleteById(name);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{name}/preview")
    public ResponseEntity<CleanupPreviewResponse> preview(
            @PathVariable String name, @RequestParam String repository) {
        var policy = cleanupPolicyRepository
                .findById(name)
                .orElseThrow(() -> new NotFoundException("Cleanup policy not found: " + name));
        return ResponseEntity.ok(preview(policy, repository));
    }

    /** The same for a policy that has not been saved. */
    @PostMapping("/preview")
    public ResponseEntity<CleanupPreviewResponse> previewUnsaved(
            @RequestParam String repository, @Valid @RequestBody CleanupPreviewRequest request) {
        requireValidPattern(request.criteria());
        var policy = new CleanupPolicyEntity();
        policy.setCriteria(request.criteria());
        return ResponseEntity.ok(preview(policy, repository));
    }

    private CleanupPreviewResponse preview(CleanupPolicyEntity policy, String repositoryName) {
        var repository = repositoryJpaRepository
                .findByName(repositoryName)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + repositoryName));
        List<AssetXO> listed = new ArrayList<>();
        var count = new AtomicInteger();
        var totalSize = new AtomicLong();
        selection.forEachPage(repository.getId(), policy, assets -> assets.forEach(asset -> {
            if (count.getAndIncrement() < PREVIEW_MAX_LISTED) {
                listed.add(toAssetXO(asset, repository));
            }
            totalSize.addAndGet(asset.getSize() != null ? asset.getSize() : 0L);
        }));
        return new CleanupPreviewResponse(listed, totalSize.get(), count.get());
    }

    /** The cleanup would stop at it every night, for all policies. */
    private static void requireValidPattern(Map<String, Object> criteria) {
        if (criteria.get("regex") instanceof String regex) {
            try {
                Pattern.compile(regex);
            } catch (PatternSyntaxException e) {
                throw new ValidationException("The path pattern is not a valid regular expression: " + e.getDescription());
            }
        }
    }

    /** @return empty if the request says nothing about repositories */
    private Optional<List<UUID>> repositoryIds(CreateCleanupPolicyRequest request) {
        if (request.repositories() == null) {
            return Optional.empty();
        }
        return Optional.of(request.repositories().stream().map(name -> {
            var repository = repositoryJpaRepository
                    .findByName(name)
                    .orElseThrow(() -> new ValidationException("Repository not found: " + name));
            if ("GROUP".equalsIgnoreCase(repository.getType())) {
                throw new ValidationException(
                        "'%s' is a group and stores nothing itself. Choose its members instead".formatted(name));
            }
            requireFormat(request, repository);
            return repository.getId();
        }).toList());
    }

    private static void requireFormat(CreateCleanupPolicyRequest request, RepositoryEntity repository) {
        if (request.format() != null && !request.format().isBlank()
                && !request.format().equals(repository.getFormat())) {
            throw new ValidationException("The policy is for %s, but '%s' is a %s repository"
                    .formatted(request.format(), repository.getName(), repository.getFormat()));
        }
    }

    private CleanupPolicyXO toXO(CleanupPolicyEntity entity) {
        return new CleanupPolicyXO(
                entity.getName(),
                entity.getFormat(),
                entity.getNotes(),
                entity.getCriteria(),
                assignments.repositoryNames(entity.getName()),
                CleanupPolicyEvaluator.unknownCriteria(entity.getCriteria()));
    }

    private AssetXO toAssetXO(AssetEntity asset, RepositoryEntity repo) {
        String downloadUrl = "/repository/" + repo.getName() + "/" + asset.getPath();
        return new AssetXO(
                asset.getId(),
                downloadUrl,
                asset.getPath(),
                repo.getName(),
                asset.getFormat(),
                asset.getChecksumMd5(),
                asset.getChecksumSha1(),
                asset.getChecksumSha256(),
                asset.getChecksumSha512(),
                asset.getContentType(),
                asset.getLastModified(),
                asset.getLastDownloaded(),
                asset.getSize() != null ? asset.getSize() : 0L);
    }
}
