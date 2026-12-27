package de.bsnsoft.megarepo.format.npm.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarball;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader.InvalidTarballException;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Supplies the manifest of versions that were published before MegaRepo stored it.
 *
 * <p>The tarball still holds the {@code package.json}, so nothing has to be published again.
 * A background pass after the start reads all of them; a version somebody asks for before the
 * pass got there is read on the spot. Either way the result is stored, and each tarball is read
 * once.
 *
 * <p>A tarball that cannot be parsed is remembered as such and served with name, version and
 * checksums, as before. A blob store that cannot be reached is not held against the version:
 * it is tried again on the next request and after the next start.
 */
@Component
public class NpmManifestBackfill {

    private static final Logger log = LoggerFactory.getLogger(NpmManifestBackfill.class);
    private static final int BATCH_SIZE = 100;

    private enum Result { STORED, UNREADABLE, UNAVAILABLE }

    private final ComponentJpaRepository componentRepository;
    private final AssetJpaRepository assetRepository;
    private final BlobStoreManager blobStoreManager;
    private final NpmTarballReader tarballReader;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile boolean stopping;

    public NpmManifestBackfill(
            ComponentJpaRepository componentRepository,
            AssetJpaRepository assetRepository,
            BlobStoreManager blobStoreManager,
            NpmTarballReader tarballReader) {
        this.componentRepository = componentRepository;
        this.assetRepository = assetRepository;
        this.blobStoreManager = blobStoreManager;
        this.tarballReader = tarballReader;
    }

    /** The manifest of a version; empty if there is none and the tarball does not yield one. */
    public Map<String, Object> manifestOf(Version version) {
        ComponentEntity component = version.component();
        if (!isDone(component)) {
            read(component, version.tarball());
        }
        return component.getAttributes().get(NpmManifest.ATTRIBUTE) instanceof Map<?, ?> manifest
                ? asManifest(manifest)
                : Map.of();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startBackgroundPass() {
        Thread.ofPlatform().name("npm-manifest-backfill").daemon().start(this::readAll);
    }

    @PreDestroy
    void stop() {
        stopping = true;
    }

    void readAll() {
        int stored = 0;
        int unreadable = 0;
        int unavailable = 0;
        UUID last = new UUID(0, 0);
        try {
            List<ComponentEntity> batch;
            do {
                batch = componentRepository.findHostedNpmWithoutManifest(last, BATCH_SIZE);
                for (ComponentEntity component : batch) {
                    if (stopping) {
                        return;
                    }
                    last = component.getId();
                    Optional<AssetEntity> tarball = assetRepository.findByRepositoryIdAndPath(
                            component.getRepositoryId(),
                            NpmHostedPackages.tarballPath(
                                    component.getNamespace(), component.getName(), component.getVersion()));
                    if (tarball.isPresent()) {
                        switch (read(component, tarball.get())) {
                            case STORED -> stored++;
                            case UNREADABLE -> unreadable++;
                            case UNAVAILABLE -> {
                                unavailable++;
                                log.warn("Could not load the npm tarball {} from the blob store",
                                        tarball.get().getPath());
                            }
                        }
                    }
                }
            } while (batch.size() == BATCH_SIZE);
        } catch (RuntimeException e) {
            if (!stopping) {
                log.warn("Reading npm manifests from stored tarballs stopped early; "
                        + "the remaining versions are read when they are requested", e);
            }
        }
        if (stored + unreadable + unavailable > 0) {
            log.info("Read the manifests of npm versions published before this release from their tarballs: "
                    + "{} stored, {} with an unreadable tarball, {} with a tarball that could not be loaded",
                    stored, unreadable, unavailable);
        }
    }

    /** Reads one tarball and stores what it says, in the database and in {@code component}. */
    private Result read(ComponentEntity component, AssetEntity asset) {
        Map<String, Object> outcome;
        Result result;
        try {
            Optional<NpmTarball> tarball = load(asset);
            if (tarball.isEmpty()) {
                throw new InvalidTarballException("no package.json in the tarball");
            }
            if (!(objectMapper.readTree(tarball.get().packageJson()) instanceof ObjectNode packageJson)) {
                throw new InvalidTarballException("package.json is not a JSON object");
            }
            outcome = Map.of(NpmManifest.ATTRIBUTE, NpmManifest.prepare(packageJson, tarball.get()));
            result = Result.STORED;
        } catch (InvalidTarballException | JsonProcessingException e) {
            String reason = e instanceof JsonProcessingException json
                    ? "package.json is not valid JSON: " + json.getOriginalMessage()
                    : e.getMessage();
            log.warn("The tarball {} has no readable manifest, its dependencies are unknown: {}",
                    asset.getPath(), reason);
            outcome = Map.of(NpmManifest.ERROR_ATTRIBUTE, NpmManifest.storable(reason));
            result = Result.UNREADABLE;
        } catch (IOException | RuntimeException e) {
            // Not a warning: this can repeat on every request. The background pass reports it.
            log.debug("Could not load the tarball {} to read its manifest: {}", asset.getPath(), e.toString());
            return Result.UNAVAILABLE;
        }

        component.getAttributes().putAll(outcome);
        try {
            componentRepository.addAttributesIfAbsent(
                    component.getId(), NpmManifest.ATTRIBUTE, objectMapper.writeValueAsString(outcome));
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Could not store the manifest of {}, it is read again next time: {}",
                    asset.getPath(), e.toString());
        }
        return result;
    }

    private Optional<NpmTarball> load(AssetEntity asset) throws IOException {
        if (asset.getBlobRef() == null) {
            throw new IOException("the asset has no content");
        }
        BlobRef ref = BlobRef.parse(asset.getBlobRef());
        Blob blob = blobStoreManager.get(ref.blobStoreName()).get(ref)
                .orElseThrow(() -> new IOException("the blob " + ref + " does not exist"));
        try (blob) {
            return tarballReader.read(blob.inputStream());
        }
    }

    private static boolean isDone(ComponentEntity component) {
        return component.getAttributes().containsKey(NpmManifest.ATTRIBUTE)
                || component.getAttributes().containsKey(NpmManifest.ERROR_ATTRIBUTE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asManifest(Map<?, ?> manifest) {
        return (Map<String, Object>) manifest;
    }
}
