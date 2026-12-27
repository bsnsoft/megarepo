package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class CleanupPolicyEvaluator {

    private final Map<String, CleanupGuard> guards;

    @Autowired
    public CleanupPolicyEvaluator(ObjectProvider<CleanupGuard> guards) {
        this(guards.stream().toList());
    }

    public CleanupPolicyEvaluator(List<CleanupGuard> guards) {
        this.guards = guards.stream().collect(Collectors.toMap(CleanupGuard::format, Function.identity()));
    }

    private static final Set<String> CRITERIA =
            Set.of("lastBlobUpdated", "lastDownloaded", "regex", "releaseType", "retainNVersions");

    /** The names of criteria this version cannot apply, sorted. A policy with one of them deletes nothing. */
    public static List<String> unknownCriteria(Map<String, Object> criteria) {
        return criteria == null
                ? List.of()
                : criteria.keySet().stream().filter(name -> !CRITERIA.contains(name)).sorted().toList();
    }

    /** Without the rules of any format. */
    public CleanupPolicyEvaluator() {
        this(List.of());
    }

    /**
     * Evaluates whether an asset should be deleted based on the given cleanup policy.
     * All criteria in the policy are ANDed together: the asset is only marked for
     * deletion when every specified criterion matches.
     *
     * <p>Note: the {@code retainNVersions} criterion cannot be evaluated per-asset;
     * use {@link #evaluateForDeletion} for batch evaluation that includes version retention.
     *
     * @return true if the asset should be deleted
     */
    public boolean shouldDelete(CleanupPolicyEntity policy, AssetEntity asset) {
        Map<String, Object> criteria = policy.getCriteria();
        // An unknown criterion would be the only one, or the strictest: ignoring it could delete
        // everything. Nexus, for instance, calls some of them differently.
        if (criteria == null || criteria.isEmpty() || !unknownCriteria(criteria).isEmpty()) {
            return false;
        }

        var now = Instant.now();
        boolean allMatch = true;

        if (criteria.containsKey("lastBlobUpdated")) {
            int days = toInt(criteria.get("lastBlobUpdated"));
            var threshold = now.minus(days, ChronoUnit.DAYS);
            allMatch = asset.getLastModified() != null && asset.getLastModified().isBefore(threshold);
        }

        if (allMatch && criteria.containsKey("lastDownloaded")) {
            int days = toInt(criteria.get("lastDownloaded"));
            var threshold = now.minus(days, ChronoUnit.DAYS);
            if (asset.getLastDownloaded() != null) {
                // The date is only written once per DownloadTracker.RESOLUTION, so the last
                // download may have been that much later. In doubt the file stays for now.
                var latestPossible = days == 0
                        ? asset.getLastDownloaded()
                        : asset.getLastDownloaded().plus(DownloadTracker.RESOLUTION);
                allMatch = latestPossible.isBefore(threshold);
            } else {
                // Never downloaded: check if created long enough ago
                allMatch = asset.getCreatedAt() != null && asset.getCreatedAt().isBefore(threshold);
            }
        }

        if (allMatch && criteria.containsKey("regex")) {
            var regex = criteria.get("regex").toString();
            allMatch = Pattern.matches(regex, asset.getPath());
        }

        if (allMatch && criteria.containsKey("releaseType")) {
            var releaseType = criteria.get("releaseType").toString();
            allMatch = matchesReleaseType(releaseType, asset);
        }

        return allMatch;
    }

    /**
     * Evaluates a batch of assets against a policy, including the {@code retainNVersions}
     * criterion that requires cross-asset version comparison.
     *
     * <p>Returns only the assets that should be deleted.
     */
    public List<AssetEntity> evaluateForDeletion(
            CleanupPolicyEntity policy,
            List<AssetEntity> assets,
            UUID repositoryId,
            ComponentJpaRepository componentRepository) {
        return evaluateForDeletion(policy, assets, findSurplusVersions(policy, repositoryId, componentRepository));
    }

    /**
     * The same for one of several batches of a repository.
     *
     * @param surplusVersions what {@link #findSurplusVersions} has found, once for all batches
     */
    List<AssetEntity> evaluateForDeletion(
            CleanupPolicyEntity policy, List<AssetEntity> assets, Optional<Set<UUID>> surplusVersions) {
        // A policy without criteria deletes nothing; shouldDelete takes care of that.
        var matching = assets.stream()
                .filter(asset -> shouldDelete(policy, asset))
                .filter(asset -> surplusVersions.isEmpty()
                        || (asset.getComponentId() != null && surplusVersions.get().contains(asset.getComponentId())))
                .toList();
        // All assets are from one repository, and that has one format.
        var guard = matching.isEmpty() ? null : guards.get(matching.getFirst().getFormat());
        return guard == null ? matching : guard.deletable(matching);
    }

    /** Tells the format of these assets, which are from one repository, that they are deleted. */
    void deleted(List<AssetEntity> gone) {
        var guard = gone.isEmpty() ? null : guards.get(gone.getFirst().getFormat());
        if (guard != null) {
            guard.deleted(gone);
        }
    }

    /**
     * The components beyond the number of versions the policy keeps, or empty if the policy
     * does not limit the number of versions.
     */
    Optional<Set<UUID>> findSurplusVersions(
            CleanupPolicyEntity policy, UUID repositoryId, ComponentJpaRepository componentRepository) {
        Map<String, Object> criteria = policy.getCriteria();
        if (criteria == null || !criteria.containsKey("retainNVersions")) {
            return Optional.empty();
        }
        return Optional.of(computeVersionDeletionSet(
                repositoryId, toInt(criteria.get("retainNVersions")), componentRepository));
    }

    /**
     * Computes the set of component IDs whose versions should be deleted based on
     * the retainNVersions policy. For each unique (namespace, name) group in the
     * repository, sorts versions by creation time (newest first) and marks all
     * versions beyond the Nth for deletion.
     */
    Set<UUID> computeVersionDeletionSet(UUID repositoryId, int retainN, ComponentJpaRepository componentRepository) {
        Set<UUID> deletionSet = new HashSet<>();

        // Group components by (namespace, name)
        var allComponents = componentRepository.findByRepositoryId(
                repositoryId, org.springframework.data.domain.Pageable.unpaged());

        Map<String, List<ComponentEntity>> grouped = new HashMap<>();
        for (var component : allComponents) {
            String key = component.getNamespace() + ":" + component.getName();
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(component);
        }

        for (var entry : grouped.values()) {
            // Sort by createdAt descending (newest first)
            entry.sort(Comparator.comparing(ComponentEntity::getCreatedAt).reversed());

            // Mark versions beyond retainN for deletion
            if (entry.size() > retainN) {
                for (int i = retainN; i < entry.size(); i++) {
                    deletionSet.add(entry.get(i).getId());
                }
            }
        }

        return deletionSet;
    }

    private boolean matchesReleaseType(String releaseType, AssetEntity asset) {
        var path = asset.getPath().toLowerCase();
        boolean isPrerelease = path.contains("-snapshot")
                || path.contains("-alpha")
                || path.contains("-beta")
                || path.contains("-rc");

        return switch (releaseType.toUpperCase()) {
            case "PRERELEASES" -> isPrerelease;
            case "RELEASES" -> !isPrerelease;
            default -> true;
        };
    }

    private int toInt(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        return Integer.parseInt(value.toString());
    }
}
