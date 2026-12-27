package de.bsnsoft.megarepo.format.npm.registry;

import de.bsnsoft.megarepo.database.entity.NpmDistTagEntity;
import de.bsnsoft.megarepo.database.repository.NpmDistTagJpaRepository;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import de.bsnsoft.megarepo.repository.firewall.identity.VersionSchemes;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The dist-tags of hosted packages.
 *
 * <p>{@code latest} follows npm: a publish moves it unless the publisher asked for another tag,
 * and the first version of a package gets it in any case. Packages published before tags were
 * stored have none; there, and after the version tagged {@code latest} was deleted, it is the
 * highest version that is not a prerelease.
 */
@Component
public class NpmDistTags {

    public static final String LATEST = "latest";

    /** npm refuses tags that read as a version, because {@code pkg@1.0} could then mean either. */
    private static final Pattern VERSION_LIKE = Pattern.compile("[v=]?\\d+(\\.[\\dxX*]+)*([-+].*)?");
    private static final Pattern VALID = Pattern.compile("[^\\s\\p{Cntrl}/]{1,200}");

    private final NpmDistTagJpaRepository repository;

    public NpmDistTags(NpmDistTagJpaRepository repository) {
        this.repository = repository;
    }

    public static boolean isValidName(String tag) {
        return VALID.matcher(tag).matches() && !VERSION_LIKE.matcher(tag).matches();
    }

    /** All tags of a package with the version each points at, {@code latest} first. */
    public Map<String, String> of(UUID repositoryId, String packageName, List<Version> versions) {
        Map<UUID, String> numbers = new LinkedHashMap<>();
        versions.forEach(version -> numbers.put(version.component().getId(), version.number()));

        Map<String, String> tags = new LinkedHashMap<>();
        defaultLatest(versions).ifPresent(version -> tags.put(LATEST, version.number()));
        for (NpmDistTagEntity tag : stored(repositoryId, packageName)) {
            String number = numbers.get(tag.getComponentId());
            if (number != null) {
                tags.put(tag.getTag(), number);
            }
        }
        return tags;
    }

    public void point(UUID repositoryId, String packageName, String tag, UUID componentId) {
        repository.point(repositoryId, packageName, tag, componentId);
    }

    public boolean remove(UUID repositoryId, String packageName, String tag) {
        return repository.remove(repositoryId, packageName, tag) > 0;
    }

    /**
     * Applies the tags of a publish.
     *
     * @param before the versions that existed before the publish
     * @param published the component of each version just published
     * @param requested the {@code dist-tags} the client sent, or {@code null} if the upload said
     *     nothing about tags, as with the web UI and REST
     */
    public void afterPublish(
            UUID repositoryId,
            String packageName,
            List<Version> before,
            Map<String, UUID> published,
            Map<String, String> requested) {
        if (requested == null) {
            moveLatestForward(repositoryId, packageName, before, published);
            return;
        }

        Map<String, UUID> known = new LinkedHashMap<>();
        before.forEach(version -> known.put(version.number(), version.component().getId()));
        known.putAll(published);

        // Pin latest before anything moves. Otherwise "npm publish --tag beta" would move it
        // for a package that has no stored latest and only prereleases.
        if (!requested.containsKey(LATEST) && !isLatestStored(repositoryId, packageName, before)) {
            UUID latest = defaultLatest(before)
                    .map(version -> version.component().getId())
                    .orElseGet(() -> published.values().iterator().next());
            point(repositoryId, packageName, LATEST, latest);
        }
        requested.forEach((tag, number) -> {
            if (known.containsKey(number)) {
                point(repositoryId, packageName, tag, known.get(number));
            }
        });
    }

    /**
     * An uploaded tarball says nothing about tags, and tarballs are often uploaded in no
     * particular order, when a registry is moved for instance. A stored {@code latest} follows
     * only to a higher release; without one, {@link #defaultLatest} already does the right thing.
     */
    private void moveLatestForward(
            UUID repositoryId, String packageName, List<Version> before, Map<String, UUID> published) {
        if (!isLatestStored(repositoryId, packageName, before)) {
            return;
        }
        String current = of(repositoryId, packageName, before).get(LATEST);
        published.forEach((number, componentId) -> {
            if (!isPrerelease(number) && VersionSchemes.SEMVER.compare(number, current) > 0) {
                point(repositoryId, packageName, LATEST, componentId);
            }
        });
    }

    /** Whether {@code latest} is stored and points at a version that can still be installed. */
    private boolean isLatestStored(UUID repositoryId, String packageName, List<Version> versions) {
        return stored(repositoryId, packageName).stream()
                .filter(tag -> tag.getTag().equals(LATEST))
                .anyMatch(tag -> versions.stream()
                        .anyMatch(version -> version.component().getId().equals(tag.getComponentId())));
    }

    private List<NpmDistTagEntity> stored(UUID repositoryId, String packageName) {
        return repository.findByRepositoryIdAndPackageNameOrderByTag(repositoryId, packageName);
    }

    private static Optional<Version> defaultLatest(List<Version> versions) {
        Comparator<Version> bySemver = (a, b) -> VersionSchemes.SEMVER.compare(a.number(), b.number());
        return versions.stream()
                .filter(version -> !isPrerelease(version.number()))
                .max(bySemver)
                .or(() -> versions.stream().max(bySemver));
    }

    private static boolean isPrerelease(String number) {
        int build = number.indexOf('+');
        return (build < 0 ? number : number.substring(0, build)).indexOf('-') >= 0;
    }
}
