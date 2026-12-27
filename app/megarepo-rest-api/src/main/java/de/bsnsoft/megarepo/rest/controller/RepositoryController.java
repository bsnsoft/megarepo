package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.repository.WritePolicy;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.core.security.SecretAttributes;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.proxy.ProxySettingsValidator;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.rest.dto.repository.CreateRepositoryRequest;
import de.bsnsoft.megarepo.rest.dto.repository.RepositoryPermissionsXO;
import de.bsnsoft.megarepo.rest.dto.repository.RepositoryXO;
import de.bsnsoft.megarepo.rest.dto.repository.UpdateRepositoryRequest;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/repositories")
public class RepositoryController {

    private final RepositoryJpaRepository repositoryJpaRepository;
    private final BlobStoreJpaRepository blobStoreJpaRepository;
    private final GroupMemberJpaRepository groupMemberJpaRepository;
    private final ComponentJpaRepository componentJpaRepository;
    private final AssetJpaRepository assetJpaRepository;
    private final FormatRegistry formatRegistry;
    private final RepositoryAccess repositoryAccess;
    private final UpstreamAvailability upstreamAvailability;
    private final ProxySettingsValidator proxySettingsValidator;

    public RepositoryController(
            RepositoryJpaRepository repositoryJpaRepository,
            BlobStoreJpaRepository blobStoreJpaRepository,
            GroupMemberJpaRepository groupMemberJpaRepository,
            ComponentJpaRepository componentJpaRepository,
            AssetJpaRepository assetJpaRepository,
            FormatRegistry formatRegistry,
            RepositoryAccess repositoryAccess,
            UpstreamAvailability upstreamAvailability,
            ProxySettingsValidator proxySettingsValidator) {
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.blobStoreJpaRepository = blobStoreJpaRepository;
        this.groupMemberJpaRepository = groupMemberJpaRepository;
        this.componentJpaRepository = componentJpaRepository;
        this.assetJpaRepository = assetJpaRepository;
        this.formatRegistry = formatRegistry;
        this.repositoryAccess = repositoryAccess;
        this.upstreamAvailability = upstreamAvailability;
        this.proxySettingsValidator = proxySettingsValidator;
    }

    @GetMapping
    public ResponseEntity<List<RepositoryXO>> list() {
        var visibility = repositoryAccess.visibility();
        var repos = repositoryJpaRepository.findAll().stream()
                .filter(repo -> visibility.names(repo) || mayChange(repo))
                .map(repo -> toXO(repo, visibility))
                .toList();
        return ResponseEntity.ok(repos);
    }

    @GetMapping("/{name}")
    public ResponseEntity<RepositoryXO> get(@PathVariable String name) {
        var entity = repositoryJpaRepository
                .findByName(name)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + name));
        return ResponseEntity.ok(toXO(entity, repositoryAccess.visibility()));
    }

    @PostMapping
    public ResponseEntity<RepositoryXO> create(@Valid @RequestBody CreateRepositoryRequest request) {
        repositoryAccess.requireMayCreate(request.format(), request.name());
        if (repositoryJpaRepository.findByName(request.name()).isPresent()) {
            throw new ValidationException("Repository already exists: " + request.name());
        }

        if (!formatRegistry.getSupportedFormats().contains(request.format())) {
            throw new ValidationException("Unsupported format: " + request.format());
        }

        if (!blobStoreJpaRepository.existsById(request.blobStoreName())) {
            throw new ValidationException("Blob store not found: " + request.blobStoreName());
        }

        var attributes = UpstreamCredentials.clean(
                normalizeAndValidateAttributes(request.type(), request.attributes()));
        requireMayGroup(Map.of(), attributes);
        if (isHosted(request.type())) {
            attributes = requestedWritePolicy(attributes)
                    .orElse(WritePolicy.defaultFor(request.format(), attributes))
                    .storeIn(attributes);
        }

        var entity = new RepositoryEntity();
        entity.setName(request.name());
        entity.setFormat(request.format());
        entity.setType(request.type());
        entity.setOnline(request.online());
        entity.setBlobStoreName(request.blobStoreName());
        entity.setAttributes(attributes);

        Instant now = Instant.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        var saved = repositoryJpaRepository.save(entity);

        // Wire group members if this is a GROUP repo
        if ("GROUP".equalsIgnoreCase(request.type())) {
            wireGroupMembers(saved);
        }

        return ResponseEntity.created(URI.create("/api/v1/repositories/" + saved.getName()))
                .body(toXO(saved, repositoryAccess.visibility()));
    }

    @PutMapping("/{name}")
    public ResponseEntity<RepositoryXO> update(
            @PathVariable String name, @Valid @RequestBody UpdateRepositoryRequest request) {
        var entity = repositoryJpaRepository
                .findByName(name)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + name));
        var attributes = RoutingRules.keepAssignment(
                entity.getAttributes(), normalizeAndValidateAttributes(entity.getType(), request.attributes()));
        requireMayGroup(entity.getAttributes(), attributes);
        if (isHosted(entity.getType())) {
            // A client that does not know the setting must not change it by leaving it out.
            attributes = requestedWritePolicy(attributes)
                    .orElse(WritePolicy.of(entity.getAttributes()))
                    .storeIn(attributes);
        }
        entity.setOnline(request.online());
        entity.setAttributes(UpstreamCredentials.merge(entity.getAttributes(), attributes));
        entity.setUpdatedAt(Instant.now());
        repositoryJpaRepository.save(entity);
        if ("GROUP".equalsIgnoreCase(entity.getType())) {
            wireGroupMembers(entity);
        }
        return ResponseEntity.ok(toXO(entity, repositoryAccess.visibility()));
    }

    @PutMapping("/{name}/members")
    public ResponseEntity<List<String>> updateMembers(
            @PathVariable String name,
            @RequestBody List<String> memberNames) {
        if (memberNames == null) {
            throw new ValidationException("Member names list must not be null");
        }
        if (memberNames.size() > 200) {
            throw new ValidationException("Too many group members (maximum 200)");
        }
        for (String memberName : memberNames) {
            if (memberName == null || memberName.isBlank() || memberName.length() > 100) {
                throw new ValidationException("Invalid member name: must be 1-100 non-blank characters");
            }
        }

        var entity = repositoryJpaRepository
                .findByName(name)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + name));

        if (!"GROUP".equalsIgnoreCase(entity.getType())) {
            throw new ValidationException("Only group repositories have members");
        }

        // Update attributes
        var attributes = withMemberNames(entity.getAttributes(), memberNames);
        requireMayGroup(entity.getAttributes(), attributes);
        entity.setAttributes(attributes);
        entity.setUpdatedAt(Instant.now());
        repositoryJpaRepository.save(entity);

        // Re-wire group members
        wireGroupMembers(entity);

        return ResponseEntity.ok(memberNames);
    }

    @GetMapping("/{name}/members")
    public ResponseEntity<List<String>> getMembers(@PathVariable String name) {
        var entity = repositoryJpaRepository
                .findByName(name)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + name));

        return ResponseEntity.ok(memberNames(entity, repositoryAccess.visibility()));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<Void> delete(@PathVariable String name) {
        var entity = repositoryJpaRepository
                .findByName(name)
                .orElseThrow(() -> new NotFoundException("Repository not found: " + name));
        // Its assets go with it, and the database notes their blobs for deletion (V27).
        repositoryJpaRepository.delete(entity);
        return ResponseEntity.noContent().build();
    }

    /** Whether the caller manages this repository, which includes seeing it. */
    private boolean mayChange(RepositoryEntity repo) {
        return repositoryAccess.mayManage(RepositoryAction.READ, repo.getFormat(), repo.getName())
                || repositoryAccess.mayManage(RepositoryAction.EDIT, repo.getFormat(), repo.getName());
    }

    /**
     * The members of a group, without those whose names the caller may not know. Whoever may
     * change the group gets them all: sending the list back must not remove any.
     */
    private List<String> memberNames(RepositoryEntity group, RepositoryAccess.Visibility visibility) {
        boolean all = mayChange(group);
        return groupMemberJpaRepository.findByGroupRepoIdOrderBySortOrder(group.getId()).stream()
                .map(m -> repositoryJpaRepository.findById(m.getMemberRepoId()))
                .filter(member -> all || member.filter(visibility::names).isPresent())
                .map(member -> member.map(RepositoryEntity::getName).orElse("unknown"))
                .toList();
    }

    /** Checks the repositories that a change adds to a group, as members or to upload to. */
    private void requireMayGroup(Map<String, Object> before, Map<String, Object> after) {
        var added = new LinkedHashSet<>(memberNames(after));
        added.removeAll(memberNames(before));
        added.forEach(repositoryAccess::requireMayGroup);
        writableMember(after)
                .filter(writable -> !writableMember(before).equals(Optional.of(writable)))
                .ifPresent(repositoryAccess::requireMayUploadThroughGroup);
    }

    private static Set<String> memberNames(Map<String, Object> attributes) {
        var names = new LinkedHashSet<String>();
        if (attributes.get("group") instanceof Map<?, ?> group && group.get("memberNames") instanceof List<?> members) {
            members.forEach(member -> names.add(String.valueOf(member)));
        }
        return names;
    }

    private static Optional<String> writableMember(Map<String, Object> attributes) {
        return attributes.get("group") instanceof Map<?, ?> group
                        && group.get("writableMember") instanceof String writable
                        && !writable.isBlank()
                ? Optional.of(writable)
                : Optional.empty();
    }

    /** The settings of a group as the caller may see them: without the names of members they may not know. */
    private Map<String, Object> groupAttributes(RepositoryEntity group, RepositoryAccess.Visibility visibility) {
        var attributes = withMemberNames(group.getAttributes(), memberNames(group, visibility));
        boolean namesWritable = mayChange(group) || writableMember(attributes)
                .flatMap(repositoryJpaRepository::findByName)
                .filter(visibility::names)
                .isPresent();
        if (!namesWritable && attributes.get("group") instanceof Map<?, ?> settings) {
            settings.remove("writableMember");
        }
        return attributes;
    }

    private static boolean isHosted(String type) {
        return "HOSTED".equalsIgnoreCase(type);
    }

    /**
     * The write policy a request names, as {@code storage.writePolicy} or in the flat form
     * {@code writePolicy}; empty if it names none.
     */
    private static Optional<WritePolicy> requestedWritePolicy(Map<String, Object> attributes) {
        Object nested = WritePolicy.nestedValue(attributes);
        Object flat = WritePolicy.flatValue(attributes);
        if (nested == null && flat == null) {
            return Optional.empty();
        }
        var policy = WritePolicy.parse(nested != null ? nested : flat);
        if (policy.isEmpty() || (flat != null && !WritePolicy.parse(flat).equals(policy))) {
            throw new ValidationException(policy.isEmpty()
                    ? "Unknown write policy '%s': use ALLOW, ALLOW_ONCE or DENY".formatted(nested != null ? nested : flat)
                    : "Two different write policies: 'writePolicy' is %s and 'storage.writePolicy' is %s"
                            .formatted(flat, nested));
        }
        return policy;
    }

    /**
     * Normalizes and validates attributes based on repository type.
     * Accepts both nested ({@code proxy.remoteUrl}) and flat ({@code remoteUrl}) structures,
     * auto-nesting the flat form when the nested form is absent.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> normalizeAndValidateAttributes(String type, Map<String, Object> attributes) {
        var result = new java.util.HashMap<>(attributes);

        if ("PROXY".equalsIgnoreCase(type)) {
            var proxyConfig = (Map<String, Object>) result.get("proxy");
            if (proxyConfig == null || !proxyConfig.containsKey("remoteUrl")) {
                // Try to auto-nest flat remoteUrl
                Object flatUrl = result.remove("remoteUrl");
                if (flatUrl instanceof String url && !url.isBlank()) {
                    var nested = new java.util.HashMap<String, Object>();
                    if (proxyConfig != null) {
                        nested.putAll(proxyConfig);
                    }
                    nested.put("remoteUrl", url);
                    result.put("proxy", nested);
                } else if (proxyConfig != null && proxyConfig.containsKey("remoteUrl")) {
                    // Already valid — do nothing
                } else {
                    throw new ValidationException(
                            "Proxy repository requires 'attributes.proxy.remoteUrl' to be present and non-empty");
                }
            }
            // Final validation: ensure remoteUrl is non-empty
            var finalProxy = (Map<String, Object>) result.get("proxy");
            Object remoteUrl = finalProxy.get("remoteUrl");
            if (!(remoteUrl instanceof String url) || url.isBlank()) {
                throw new ValidationException(
                        "Proxy repository requires 'attributes.proxy.remoteUrl' to be present and non-empty");
            }
            proxySettingsValidator.validate(finalProxy);
        }

        if ("GROUP".equalsIgnoreCase(type)) {
            var groupConfig = (Map<String, Object>) result.get("group");
            if (groupConfig == null || !groupConfig.containsKey("memberNames")) {
                // Try to auto-nest flat memberNames
                Object flatMembers = result.remove("memberNames");
                if (flatMembers instanceof List<?> members) {
                    var nested = new java.util.HashMap<String, Object>();
                    if (groupConfig != null) {
                        nested.putAll(groupConfig);
                    }
                    nested.put("memberNames", members);
                    result.put("group", nested);
                } else if (groupConfig != null && groupConfig.containsKey("memberNames")) {
                    // Already valid — do nothing
                } else {
                    throw new ValidationException(
                            "Group repository requires 'attributes.group.memberNames' to be present");
                }
            }
            // Final validation: ensure memberNames exists
            var finalGroup = (Map<String, Object>) result.get("group");
            if (!(finalGroup.get("memberNames") instanceof List<?>)) {
                throw new ValidationException(
                        "Group repository requires 'attributes.group.memberNames' to be present");
            }
        }

        return result;
    }

    @SuppressWarnings("unchecked")
    private void wireGroupMembers(RepositoryEntity groupEntity) {
        // Clear existing members
        groupMemberJpaRepository.deleteAll(
                groupMemberJpaRepository.findByGroupRepoIdOrderBySortOrder(groupEntity.getId()));

        // Extract member names from attributes
        var attrs = groupEntity.getAttributes();
        var groupConfig = (Map<String, Object>) attrs.getOrDefault("group", Map.of());
        var memberNames = (List<String>) groupConfig.getOrDefault("memberNames", List.of());

        // Create member entries
        for (int i = 0; i < memberNames.size(); i++) {
            String memberName = memberNames.get(i);
            var memberRepo = repositoryJpaRepository.findByName(memberName);
            if (memberRepo.isPresent()) {
                var member = new GroupMemberEntity();
                member.setGroupRepoId(groupEntity.getId());
                member.setMemberRepoId(memberRepo.get().getId());
                member.setSortOrder(i);
                groupMemberJpaRepository.save(member);
            }
        }
    }

    /** Replaces the member list and keeps the other settings of the group, such as {@code writableMember}. */
    private static Map<String, Object> withMemberNames(Map<String, Object> attributes, List<String> memberNames) {
        var group = new java.util.HashMap<String, Object>();
        if (attributes.get("group") instanceof Map<?, ?> existing) {
            existing.forEach((key, value) -> group.put(String.valueOf(key), value));
        }
        group.put("memberNames", memberNames);
        var result = new java.util.HashMap<>(attributes);
        result.put("group", group);
        return result;
    }

    private RepositoryXO toXO(RepositoryEntity entity, RepositoryAccess.Visibility visibility) {
        String url = "/repository/" + entity.getName();

        // For group repos, include member names in attributes
        var attrs = entity.getAttributes();
        if ("GROUP".equalsIgnoreCase(entity.getType())) {
            attrs = groupAttributes(entity, visibility);
        }

        long componentCount = componentJpaRepository.countByRepositoryId(entity.getId());
        long assetCount = assetJpaRepository.countByRepositoryId(entity.getId());
        Long totalSizeOrNull = assetJpaRepository.sumSizeByRepositoryId(entity.getId());
        long totalSize = totalSizeOrNull != null ? totalSizeOrNull : 0L;

        return new RepositoryXO(
                entity.getName(),
                entity.getFormat(),
                entity.getType(),
                url,
                entity.isOnline(),
                entity.getBlobStoreName(),
                SecretAttributes.redact(attrs),
                componentCount,
                assetCount,
                totalSize,
                upstreamAvailability.outageOf(entity.getName()).orElse(null),
                permissions(entity));
    }

    private RepositoryPermissionsXO permissions(RepositoryEntity repo) {
        String format = repo.getFormat();
        String name = repo.getName();
        return new RepositoryPermissionsXO(
                repositoryAccess.mayUse(RepositoryAction.ADD, format, name)
                        || repositoryAccess.mayUse(RepositoryAction.EDIT, format, name),
                repositoryAccess.mayDeleteArtifacts(format, name),
                repositoryAccess.mayManage(RepositoryAction.EDIT, format, name),
                repositoryAccess.mayManage(RepositoryAction.DELETE, format, name));
    }
}
