package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
        return Optional.of(componentRepository.findSurplusVersions(
                repositoryId, toInt(criteria.get("retainNVersions"))));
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
