package de.bsnsoft.megarepo.format.maven.metadata;

import java.util.List;

/**
 * @param version of a snapshot, {@code null} in the metadata of an artifact
 * @param plugins of a group: which plugin a prefix like {@code versions} stands for. {@code null} if
 *     there are none
 */
public record MavenMetadataModel(
        String groupId,
        String artifactId,
        String version,
        Versioning versioning,
        List<Plugin> plugins) {

    public MavenMetadataModel(String groupId, String artifactId, String version, Versioning versioning) {
        this(groupId, artifactId, version, versioning, null);
    }

    public record Versioning(
            String latest,
            String release,
            List<String> versions,
            String lastUpdated,
            SnapshotInfo snapshot,
            List<SnapshotVersion> snapshotVersions) {}

    /** @param timestamp {@code null} if the files are called {@code -SNAPSHOT} */
    public record SnapshotInfo(String timestamp, int buildNumber) {}

    public record SnapshotVersion(String classifier, String extension, String value, String updated) {}

    public record Plugin(String name, String prefix, String artifactId) {}
}
