package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.ComponentAssets;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Finds the manifest and the layers behind an entry of the component list. */
@Component
public class DockerImageAssets implements ComponentAssets {

    private final DockerAssets assets;
    private final AssetJpaRepository assetRepository;

    public DockerImageAssets(DockerAssets assets, AssetJpaRepository assetRepository) {
        this.assets = assets;
        this.assetRepository = assetRepository;
    }

    @Override
    public String format() {
        return "docker";
    }

    @Override
    public Optional<AssetEntity> mainAsset(ComponentEntity component) {
        return assetRepository.findByRepositoryIdAndPath(
                component.getRepositoryId(), DockerAssets.manifestPath(image(component), component.getVersion()));
    }

    /** The manifest, then the config and the layers in its order, or the manifests of the platforms. */
    @Override
    public List<AssetEntity> allAssets(ComponentEntity component) {
        AssetEntity manifest = mainAsset(component).orElse(null);
        if (manifest == null) {
            return List.of();
        }
        List<String> paths = new ArrayList<>();
        try {
            DockerManifestContent content = assets.readManifest(manifest.getBlobRef());
            content.requiredBlobs().forEach(digest -> paths.add(DockerAssets.blobPath(image(component), digest)));
            content.children().forEach(digest -> paths.add(DockerAssets.manifestPath(image(component), digest)));
        } catch (IOException e) {
            // GET /api/v1/admin/missing-blobs reports it. What is known of the image is still worth showing.
            return List.of(manifest);
        }
        List<AssetEntity> parts = assetRepository.findByRepositoryIdAndPathIn(component.getRepositoryId(), paths);
        List<AssetEntity> all = new ArrayList<>(List.of(manifest));
        parts.stream()
                .sorted(Comparator.comparingInt(part -> paths.indexOf(part.getPath())))
                .forEach(all::add);
        return all;
    }

    @Override
    public boolean deleteIfGone(ComponentEntity component) {
        return assets.removeFromLists(
                component.getRepositoryId(),
                List.of(DockerAssets.manifestPath(image(component), component.getVersion()))) > 0;
    }

    private static String image(ComponentEntity component) {
        String namespace = component.getNamespace();
        return namespace == null || namespace.isEmpty()
                ? component.getName()
                : namespace + "/" + component.getName();
    }
}
