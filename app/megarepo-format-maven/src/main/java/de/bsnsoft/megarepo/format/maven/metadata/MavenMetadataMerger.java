package de.bsnsoft.megarepo.format.maven.metadata;

import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.Plugin;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.SnapshotVersion;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.Versioning;
import de.bsnsoft.megarepo.repository.firewall.identity.VersionSchemes;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;

@Component
public class MavenMetadataMerger {

    private static final Comparator<String> BY_TIME = Comparator.nullsFirst(Comparator.naturalOrder());

    /**
     * Merges what the members of a group say about the same path into one answer.
     *
     * <ul>
     *   <li>Versions of an artifact: all of them, in the order of Maven, with latest and release
     *       calculated anew.
     *   <li>Files of a snapshot: the newest of each kind.
     *   <li>Plugins of a group: all of them. If two claim a prefix, the first member decides, as it
     *       does for files.
     * </ul>
     */
    public MavenMetadataModel mergeMetadata(List<MavenMetadataModel> sources) {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("Cannot merge empty metadata list");
        }

        if (sources.size() == 1) {
            return sources.getFirst();
        }

        return new MavenMetadataModel(
                first(sources, MavenMetadataModel::groupId),
                first(sources, MavenMetadataModel::artifactId),
                first(sources, MavenMetadataModel::version),
                mergeVersioning(sources.stream().map(MavenMetadataModel::versioning).filter(Objects::nonNull).toList()),
                mergePlugins(sources));
    }

    private static String first(List<MavenMetadataModel> sources, Function<MavenMetadataModel, String> field) {
        return sources.stream().map(field).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static Versioning mergeVersioning(List<Versioning> sources) {
        if (sources.isEmpty()) {
            return null;
        }
        List<String> versions = all(sources, Versioning::versions)
                .distinct()
                .sorted(VersionSchemes.MAVEN::compare)
                .toList();
        String latest = versions.isEmpty() ? null : versions.getLast();
        String release = versions.stream()
                .filter(v -> !v.endsWith("-SNAPSHOT"))
                .reduce((first, second) -> second)
                .orElse(null);

        Versioning newest = sources.stream()
                .max(Comparator.comparing(Versioning::lastUpdated, BY_TIME))
                .orElseThrow();
        Versioning newestSnapshot = sources.stream()
                .filter(source -> source.snapshot() != null)
                .max(Comparator.comparing(Versioning::lastUpdated, BY_TIME))
                .orElse(newest);
        Map<String, SnapshotVersion> files = new LinkedHashMap<>();
        all(sources, Versioning::snapshotVersions).forEach(file -> files.merge(
                file.extension() + ":" + file.classifier(),
                file,
                (one, other) -> BY_TIME.compare(one.updated(), other.updated()) >= 0 ? one : other));

        return new Versioning(latest, release, versions, newest.lastUpdated(), newestSnapshot.snapshot(),
                List.copyOf(files.values()));
    }

    private static <T> Stream<T> all(List<Versioning> sources, Function<Versioning, List<T>> field) {
        return sources.stream().map(field).filter(Objects::nonNull).flatMap(Collection::stream);
    }

    private static List<Plugin> mergePlugins(List<MavenMetadataModel> sources) {
        Map<String, Plugin> plugins = new LinkedHashMap<>();
        sources.stream()
                .map(MavenMetadataModel::plugins)
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .forEach(plugin -> plugins.putIfAbsent(plugin.prefix(), plugin));
        return plugins.isEmpty() ? null : List.copyOf(plugins.values());
    }
}
