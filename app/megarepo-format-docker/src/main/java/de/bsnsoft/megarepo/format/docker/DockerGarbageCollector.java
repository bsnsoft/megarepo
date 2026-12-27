package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.format.docker.DockerAssets.ManifestRow;
import de.bsnsoft.megarepo.repository.assets.AssetRows.StoredRow;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

/**
 * Garbage collector for Docker repositories.
 *
 * <p>Deletes layers and configs that no manifest of the repository refers to, which is what
 * remains after a manifest was deleted or a push was given up. Manifests are never deleted
 * here: every manifest counts as an image, also one that has no tag, belongs to an index, or
 * is attached to another image as a signature.
 *
 * <p>A push uploads the layers first and the manifest last. Until then nothing refers to the
 * layers, so they are left alone for a grace period; see {@link DockerAssets} for how that is
 * kept up when a push relies on a layer that was there before.
 *
 * <p>Registered as task type {@code docker.gc} in the task framework.
 */
@Component
public class DockerGarbageCollector {

    private static final Logger log = LoggerFactory.getLogger(DockerGarbageCollector.class);
    private static final String TASK_TYPE = "docker.gc";
    private static final String FORMAT = "docker";

    private final DockerAssets assets;
    private final DockerUploads uploads;
    private final RepositoryJpaRepository repositoryRepository;
    private final TaskRunner taskRunner;
    private final Duration gracePeriod;

    public DockerGarbageCollector(
            DockerAssets assets,
            DockerUploads uploads,
            RepositoryJpaRepository repositoryRepository,
            TaskRunner taskRunner,
            DockerProperties properties) {
        this.assets = assets;
        this.uploads = uploads;
        this.repositoryRepository = repositoryRepository;
        this.taskRunner = taskRunner;
        this.gracePeriod = properties.gc().gracePeriod();
    }

    @PostConstruct
    void register() {
        taskRunner.registerHandler(TASK_TYPE, this::execute);
    }

    /**
     * @throws IllegalStateException if a repository was left out because one of its manifests
     *     cannot be read; all others have been cleaned up by then
     */
    public void execute() {
        log.info("Starting Docker garbage collection");
        uploads.discardIdle();

        var dockerRepos = repositoryRepository.findByFormat(FORMAT);
        int totalDeleted = 0;
        List<String> skipped = new ArrayList<>();
        for (var repo : dockerRepos) {
            try {
                totalDeleted += collectGarbage(repo.getId(), repo.getName());
            } catch (UnreadableManifestException e) {
                log.error("Docker GC skipped repository '{}': {}", repo.getName(), e.getMessage(), e.getCause());
                skipped.add("'" + repo.getName() + "': " + e.getMessage());
            }
        }

        log.info("Docker GC complete: deleted {} orphaned blob(s) across {} repository(ies)",
                totalDeleted, dockerRepos.size() - skipped.size());
        if (!skipped.isEmpty()) {
            throw new IllegalStateException("Nothing was deleted from " + String.join("; ", skipped)
                    + " Without this manifest it is unknown which layers are in use. Push the image again or"
                    + " delete the manifest.");
        }
    }

    private int collectGarbage(UUID repoId, String repoName) {
        Instant cutoff = Instant.now().minus(gracePeriod);
        List<StoredRow> candidates = assets.blobsUntouchedSince(repoId, cutoff);
        if (candidates.isEmpty()) {
            log.debug("Docker GC for repo '{}': nothing older than {}", repoName, cutoff);
            return 0;
        }
        Set<String> referenced = referencedDigests(assets.manifests(repoId));

        int deleted = 0;
        for (StoredRow blob : candidates) {
            stopIfInterrupted();
            String digest = blob.path().substring(blob.path().indexOf("/blobs/") + "/blobs/".length());
            if (!referenced.contains(digest) && assets.deleteIfUntouchedSince(blob, cutoff)) {
                log.debug("Deleted orphaned Docker blob: {}", blob.path());
                deleted++;
            }
        }
        log.info("Docker GC for repo '{}': deleted {} orphaned blob(s)", repoName, deleted);
        return deleted;
    }

    private Set<String> referencedDigests(List<ManifestRow> manifests) {
        // The tags of a manifest and its digest are separate rows with the same content.
        Collection<List<ManifestRow>> byContent = manifests.stream()
                .collect(Collectors.groupingBy(row -> row.checksum() == null ? row.path() : row.checksum()))
                .values();

        Set<String> digests = new HashSet<>();
        for (List<ManifestRow> copies : byContent) {
            stopIfInterrupted();
            digests.addAll(readAny(copies));
        }
        return digests;
    }

    /** One readable copy is enough. */
    private Set<String> readAny(List<ManifestRow> copies) {
        Exception cause = null;
        for (ManifestRow copy : copies) {
            try {
                return DockerManifestContent.digestsIn(assets.readContent(copy.blobRef()));
            } catch (IOException | RuntimeException e) {
                cause = e;
            }
        }
        throw new UnreadableManifestException(copies, cause);
    }

    private static void stopIfInterrupted() {
        if (Thread.interrupted()) {
            throw new CancellationException("Docker garbage collection was interrupted");
        }
    }

    private static final class UnreadableManifestException extends RuntimeException {

        UnreadableManifestException(List<ManifestRow> copies, Exception cause) {
            super(copies.stream().map(ManifestRow::path).sorted().collect(Collectors.joining(", "))
                    + " cannot be read (" + cause.getMessage() + ").", cause);
        }
    }
}
