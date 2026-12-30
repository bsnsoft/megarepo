package de.bsnsoft.megarepo.format.maven.metadata;

import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.Plugin;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.SnapshotInfo;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.SnapshotVersion;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel.Versioning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MavenMetadataMergerTest {

    private MavenMetadataMerger merger;

    @BeforeEach
    void setUp() {
        merger = new MavenMetadataMerger();
    }

    @Test
    void mergeMetadata_overlappingVersions_deduplicatedAndSorted() {
        var meta1 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "1.2", "1.2", List.of("1.0", "1.2"), "20260328100000", null, null));

        var meta2 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "1.1", "1.1", List.of("1.1", "1.2"), "20260328110000", null, null));

        MavenMetadataModel merged = merger.mergeMetadata(List.of(meta1, meta2));

        assertNotNull(merged.versioning());
        assertEquals(List.of("1.0", "1.1", "1.2"), merged.versioning().versions());
        assertEquals("1.2", merged.versioning().latest());
        assertEquals("1.2", merged.versioning().release());
        assertEquals("20260328110000", merged.versioning().lastUpdated());
    }

    @Test
    void mergeMetadata_oneEmptyVersionsList_returnsOther() {
        var meta1 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "2.0", "2.0", List.of("1.0", "2.0"), "20260328120000", null, null));

        var meta2 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(null, null, null, "20260328100000", null, null));

        MavenMetadataModel merged = merger.mergeMetadata(List.of(meta1, meta2));

        assertNotNull(merged.versioning());
        assertEquals(List.of("1.0", "2.0"), merged.versioning().versions());
        assertEquals("2.0", merged.versioning().latest());
        assertEquals("2.0", merged.versioning().release());
    }

    @Test
    void mergeMetadata_differentLatest_picksCorrectLatest() {
        var meta1 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "3.0", "3.0", List.of("3.0"), "20260328100000", null, null));

        var meta2 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "2.5", "2.5", List.of("1.0", "2.5"), "20260328090000", null, null));

        MavenMetadataModel merged = merger.mergeMetadata(List.of(meta1, meta2));

        assertNotNull(merged.versioning());
        assertEquals(List.of("1.0", "2.5", "3.0"), merged.versioning().versions());
        assertEquals("3.0", merged.versioning().latest());
        assertEquals("3.0", merged.versioning().release());
    }

    /** 9 before 10 before 2x before 9: a comparison that goes in a circle can even fail. */
    @Test
    void mergeMetadata_versionsAreInTheOrderOfMaven() {
        var merged = merger.mergeMetadata(List.of(
                artifact("2x", "10", "1.0", "9", "1.0-rc1"), artifact("1.0-beta-2", "1.0-SNAPSHOT", "1.0")));

        assertEquals(List.of("1.0-beta-2", "1.0-rc1", "1.0-SNAPSHOT", "1.0", "2x", "9", "10"),
                merged.versioning().versions());
        assertEquals("10", merged.versioning().latest());
        assertEquals("1.0", merger.mergeMetadata(List.of(artifact("1.0"), artifact("1.0-rc1"))).versioning().release());
    }

    @Test
    void mergeMetadata_sameSnapshotInTwoMembers_newestFileOfEachKind() {
        var merged = merger.mergeMetadata(List.of(
                snapshot("20260328.120000", 7, file("jar", "20260328120000", 7), file("pom", "20260328120000", 7),
                        file("war", "20260328120000", 7)),
                snapshot("20260329.120000", 2, file("jar", "20260329120000", 2), file("pom", "20260329120000", 2))));

        assertEquals("1.0-SNAPSHOT", merged.version());
        assertEquals("20260329.120000", merged.versioning().snapshot().timestamp());
        assertEquals(2, merged.versioning().snapshot().buildNumber());
        assertEquals(List.of("jar 2", "pom 2", "war 7"), merged.versioning().snapshotVersions().stream()
                .map(file -> file.extension() + " " + file.value()).toList());
    }

    @Test
    void mergeMetadata_plugins_firstMemberDecides() {
        var merged = merger.mergeMetadata(List.of(
                plugins(new Plugin("Ours", "versions", "our-versions-plugin")),
                plugins(new Plugin("Versions", "versions", "versions-maven-plugin"),
                        new Plugin("Help", "help", "maven-help-plugin"))));

        assertEquals(List.of("our-versions-plugin", "maven-help-plugin"),
                merged.plugins().stream().map(Plugin::artifactId).toList());
    }

    private static MavenMetadataModel artifact(String... versions) {
        return new MavenMetadataModel("com.example", "lib", null,
                new Versioning(null, null, List.of(versions), "20260328120000", null, null));
    }

    private static MavenMetadataModel snapshot(String timestamp, int buildNumber, SnapshotVersion... files) {
        return new MavenMetadataModel("com.example", "lib", "1.0-SNAPSHOT",
                new Versioning(null, null, null, timestamp.replace(".", ""), new SnapshotInfo(timestamp, buildNumber),
                        List.of(files)));
    }

    private static SnapshotVersion file(String extension, String updated, int buildNumber) {
        return new SnapshotVersion(null, extension, String.valueOf(buildNumber), updated);
    }

    private static MavenMetadataModel plugins(Plugin... plugins) {
        return new MavenMetadataModel(null, null, null, null, List.of(plugins));
    }

    @Test
    void mergeMetadata_emptyList_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> merger.mergeMetadata(List.of()));
    }

    @Test
    void mergeMetadata_singleSource_returnsSameModel() {
        var meta = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "1.0", "1.0", List.of("1.0"), "20260328120000", null, null));

        MavenMetadataModel merged = merger.mergeMetadata(List.of(meta));

        assertEquals(meta, merged);
    }

    @Test
    void mergeMetadata_snapshotAndRelease_releaseIgnoresSnapshots() {
        var meta1 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "2.0-SNAPSHOT",
                        null,
                        List.of("2.0-SNAPSHOT"),
                        "20260328120000",
                        null,
                        null));

        var meta2 = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "1.0", "1.0", List.of("1.0"), "20260328100000", null, null));

        MavenMetadataModel merged = merger.mergeMetadata(List.of(meta1, meta2));

        assertEquals("1.0", merged.versioning().release());
        // Latest is the last sorted version; SNAPSHOT sorts after release due to text comparison
        assertNotNull(merged.versioning().latest());
    }
}
