package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.format.docker.DockerAssets.ManifestRow;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What a cleanup policy may delete from a Docker repository:
 *
 * <ul>
 *   <li><b>Tags</b>, as the policy says.
 *   <li><b>Manifests</b> stored under their digest, if nothing that stays needs them: no tag
 *       points to them, no index lists them, and they are not attached to an image
 *       ({@code subject}, as signatures are).
 *   <li><b>Layers and configs never.</b> A client that has a layer does not download it
 *       again, so its age says nothing. {@link DockerGarbageCollector} deletes them once no
 *       manifest refers to them.
 * </ul>
 */
@Component
public class DockerCleanupGuard implements CleanupGuard {

    private static final Logger log = LoggerFactory.getLogger(DockerCleanupGuard.class);

    private static final String MANIFESTS = "/manifests/";

    /** A tag that belongs to an image: {@code sha256-<digest>} lists what is attached to it, cosign appends a type. */
    private static final Pattern ATTACHED_TAG = Pattern.compile("sha256-([a-f0-9]{64})(\\..+)?");

    private final DockerAssets assets;

    public DockerCleanupGuard(DockerAssets assets) {
        this.assets = assets;
    }

    @Override
    public String format() {
        return "docker";
    }

    @Override
    public List<AssetEntity> deletable(List<AssetEntity> matching) {
        Map<String, List<AssetEntity>> byImage = matching.stream()
                .filter(asset -> asset.getPath().contains(MANIFESTS))
                .collect(Collectors.groupingBy(asset -> imageOf(asset.getPath())));
        List<AssetEntity> deletable = new ArrayList<>();
        byImage.forEach((image, manifests) -> deletable.addAll(deletableOfImage(image, manifests)));
        return deletable;
    }

    @Override
    public void deleted(List<AssetEntity> gone) {
        assets.removeFromLists(
                gone.getFirst().getRepositoryId(), gone.stream().map(AssetEntity::getPath).toList());
    }

    private List<AssetEntity> deletableOfImage(String image, List<AssetEntity> matching) {
        UUID repositoryId = matching.getFirst().getRepositoryId();
        List<ManifestRow> rows = assets.manifests(repositoryId, image);
        Map<String, Set<String>> neededBy = neededBy(repositoryId, image, rows);

        Set<String> going = matching.stream().map(AssetEntity::getPath).collect(Collectors.toCollection(HashSet::new));
        if (neededBy == null) {
            going.removeIf(path -> DockerDigest.isValid(referenceOf(path)));
            neededBy = Map.of();
        }
        // Whatever stays can keep something else, which again can keep something else.
        boolean changed = true;
        while (changed) {
            Set<String> staying = rows.stream()
                    .filter(row -> !going.contains(row.path()))
                    .map(row -> DockerDigest.PREFIX + row.checksum())
                    .collect(Collectors.toSet());
            Map<String, Set<String>> needs = neededBy;
            changed = going.removeIf(path -> isNeeded(referenceOf(path), staying, needs));
        }
        return matching.stream().filter(asset -> going.contains(asset.getPath())).toList();
    }

    /** @param staying the digests of the manifests that stay, under whatever name */
    private static boolean isNeeded(String reference, Set<String> staying, Map<String, Set<String>> neededBy) {
        if (DockerDigest.isValid(reference)) {
            return staying.contains(reference)
                    || neededBy.getOrDefault(reference, Set.of()).stream().anyMatch(staying::contains);
        }
        Matcher attached = ATTACHED_TAG.matcher(reference);
        return attached.matches() && staying.contains(DockerDigest.PREFIX + attached.group(1));
    }

    /**
     * For each digest the manifests that must be gone before it may go: the indexes that list
     * it, and the image it is attached to.
     *
     * @return {@code null} if a manifest cannot be read, so that nobody knows
     */
    private Map<String, Set<String>> neededBy(UUID repositoryId, String image, List<ManifestRow> rows) {
        Map<String, Set<String>> neededBy = new HashMap<>();
        Set<String> read = new HashSet<>();
        for (ManifestRow row : rows) {
            String digest = DockerDigest.PREFIX + row.checksum();
            if (read.contains(digest)) {
                continue;
            }
            try {
                DockerManifestContent content = assets.readManifest(row.blobRef());
                content.children().forEach(child ->
                        neededBy.computeIfAbsent(child, key -> new HashSet<>()).add(digest));
                content.subject().ifPresent(subject ->
                        neededBy.computeIfAbsent(digest, key -> new HashSet<>()).add(subject));
                read.add(digest);
            } catch (IOException | RuntimeException e) {
                log.debug("Cannot read {}: {}", row.path(), e.getMessage());
            }
        }
        Set<String> unread = rows.stream()
                .filter(row -> !read.contains(DockerDigest.PREFIX + row.checksum()))
                .map(ManifestRow::path)
                .collect(Collectors.toSet());
        if (!unread.isEmpty()) {
            log.warn("Cleanup deletes only tags of image {} (repository {}): what else is in use is unknown, "
                    + "because {} cannot be read", image, repositoryId, unread);
            return null;
        }
        return neededBy;
    }

    private static String imageOf(String path) {
        return path.substring("v2/".length(), path.indexOf(MANIFESTS));
    }

    private static String referenceOf(String path) {
        return path.substring(path.indexOf(MANIFESTS) + MANIFESTS.length());
    }
}
