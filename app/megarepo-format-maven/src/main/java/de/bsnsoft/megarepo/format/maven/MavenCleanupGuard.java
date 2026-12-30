package de.bsnsoft.megarepo.format.maven;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.format.maven.metadata.HostedMetadata;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupGuard;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Keeps {@code maven-metadata.xml} for as long as there is a version of the artifact.
 *
 * <p>Builds with fixed versions never ask for this file, so a policy that goes by the last download
 * would delete it while its versions are in daily use. The next "mvn deploy" would then begin a new
 * one, with nothing but its own version in it. And without the one of a snapshot version, Maven does
 * not find the snapshot at all.
 */
@Component
public class MavenCleanupGuard implements CleanupGuard {

    private final HostedMetadata metadata;

    public MavenCleanupGuard(HostedMetadata metadata) {
        this.metadata = metadata;
    }

    @Override
    public String format() {
        return "maven2";
    }

    /** The file goes in the run after the one that has deleted the last version. */
    @Override
    public List<AssetEntity> deletable(List<AssetEntity> matching) {
        return matching.stream()
                .filter(asset -> !asset.getPath().endsWith("/maven-metadata.xml")
                        || !metadata.isNeeded(asset.getRepositoryId(), asset.getPath()))
                .toList();
    }
}
