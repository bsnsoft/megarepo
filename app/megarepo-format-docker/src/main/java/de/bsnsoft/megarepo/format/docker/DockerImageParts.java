package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.repository.AssetParts;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Finds images that cannot be pulled because a layer or the manifest of a platform is not there. */
@Component
public class DockerImageParts implements AssetParts {

    private final DockerAssets assets;

    public DockerImageParts(DockerAssets assets) {
        this.assets = assets;
    }

    @Override
    public String format() {
        return "docker";
    }

    @Override
    public List<String> missingParts(UUID repositoryId, String path, String blobRef) {
        if (!path.contains("/manifests/")) {
            return List.of();
        }
        try {
            DockerManifestContent content = assets.readManifest(blobRef);
            Set<String> missing = new TreeSet<>(content.requiredBlobs());
            missing.addAll(content.children());
            missing.removeAll(assets.known(repositoryId, missing));
            return List.copyOf(missing);
        } catch (IOException e) {
            return List.of(e.getMessage());
        }
    }
}
