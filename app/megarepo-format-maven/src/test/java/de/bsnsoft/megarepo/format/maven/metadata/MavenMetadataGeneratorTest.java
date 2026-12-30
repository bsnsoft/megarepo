package de.bsnsoft.megarepo.format.maven.metadata;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MavenMetadataGeneratorTest {

    @Mock
    private ComponentJpaRepository componentJpaRepository;

    @Mock
    private AssetJpaRepository assetJpaRepository;

    @Mock
    private AssetStore assetStore;

    private MavenMetadataGenerator generator;

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final RepositoryConfig REPO = new RepositoryConfig(
            REPO_ID, "maven-releases", "maven2", RepositoryType.HOSTED, true, "default", Map.of());

    @BeforeEach
    void setUp() {
        generator = new MavenMetadataGenerator(componentJpaRepository, assetJpaRepository, assetStore);
    }

    @Test
    void generateMetadata_threeVersions_correctXmlWithSortedVersionsAndLatestAndRelease() {
        var components = List.of(
                createComponent("com.example", "my-lib", "1.0"),
                createComponent("com.example", "my-lib", "1.2"),
                createComponent("com.example", "my-lib", "1.1"));

        when(componentJpaRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, "com.example", "my-lib"))
                .thenReturn(components);

        String xml = generator.generateMetadata(REPO, "com.example", "my-lib");

        assertNotNull(xml);
        assertTrue(xml.contains("<groupId>com.example</groupId>"));
        assertTrue(xml.contains("<artifactId>my-lib</artifactId>"));
        assertTrue(xml.contains("<latest>1.2</latest>"));
        assertTrue(xml.contains("<release>1.2</release>"));

        // Verify versions are sorted
        int idx10 = xml.indexOf("<version>1.0</version>");
        int idx11 = xml.indexOf("<version>1.1</version>");
        int idx12 = xml.indexOf("<version>1.2</version>");
        assertTrue(idx10 < idx11, "1.0 should come before 1.1");
        assertTrue(idx11 < idx12, "1.1 should come before 1.2");

        // Verify asset was stored
        assertEquals("com/example/my-lib/maven-metadata.xml", recordedPath());
    }

    @Test
    void generateMetadata_onlySnapshots_releaseIsAbsent() {
        var components = List.of(
                createComponent("org.test", "snap-lib", "1.0-SNAPSHOT"),
                createComponent("org.test", "snap-lib", "2.0-SNAPSHOT"));

        when(componentJpaRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, "org.test", "snap-lib"))
                .thenReturn(components);

        String xml = generator.generateMetadata(REPO, "org.test", "snap-lib");

        assertTrue(xml.contains("<latest>2.0-SNAPSHOT</latest>"));
        assertFalse(xml.contains("<release>"), "No release element when all versions are snapshots");
    }

    @Test
    void serializeAndParse_roundTrip_producesEquivalentModel() {
        var model = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning(
                        "2.0",
                        "2.0",
                        List.of("1.0", "1.5", "2.0"),
                        "20260328120000",
                        null,
                        null));

        String xml = generator.serializeToXml(model);
        MavenMetadataModel parsed = generator.parseFromXml(xml);

        assertEquals(model.groupId(), parsed.groupId());
        assertEquals(model.artifactId(), parsed.artifactId());
        assertEquals(model.version(), parsed.version());
        assertNotNull(parsed.versioning());
        assertEquals(model.versioning().latest(), parsed.versioning().latest());
        assertEquals(model.versioning().release(), parsed.versioning().release());
        assertEquals(model.versioning().versions(), parsed.versioning().versions());
        assertEquals(model.versioning().lastUpdated(), parsed.versioning().lastUpdated());
    }

    @Test
    void serializeToXml_lastUpdated_hasCorrectFormat() {
        var model = new MavenMetadataModel(
                "com.example",
                "my-lib",
                null,
                new MavenMetadataModel.Versioning("1.0", "1.0", List.of("1.0"), "20260328153045", null, null));

        String xml = generator.serializeToXml(model);

        assertTrue(xml.contains("<lastUpdated>20260328153045</lastUpdated>"));
        // Verify the format matches yyyyMMddHHmmss (14 digits)
        assertTrue(xml.matches("(?s).*<lastUpdated>\\d{14}</lastUpdated>.*"));
    }

    @Test
    void generateMetadata_storesAssetAtCorrectPath() {
        var components = List.of(createComponent("com.example.deep", "artifact", "1.0"));

        when(componentJpaRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, "com.example.deep", "artifact"))
                .thenReturn(components);

        generator.generateMetadata(REPO, "com.example.deep", "artifact");

        // Verify the asset is stored at the correct Maven path
        assertEquals("com/example/deep/artifact/maven-metadata.xml", recordedPath());
    }

    @Test
    void parseFromXml_withSnapshotInfo_parsesCorrectly() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <metadata>
                  <groupId>com.example</groupId>
                  <artifactId>my-lib</artifactId>
                  <version>1.0-SNAPSHOT</version>
                  <versioning>
                    <snapshot>
                      <timestamp>20260328.120000</timestamp>
                      <buildNumber>3</buildNumber>
                    </snapshot>
                    <snapshotVersions>
                      <snapshotVersion>
                        <extension>jar</extension>
                        <value>1.0-20260328.120000-3</value>
                        <updated>20260328120000</updated>
                      </snapshotVersion>
                    </snapshotVersions>
                    <lastUpdated>20260328120000</lastUpdated>
                  </versioning>
                </metadata>
                """;

        MavenMetadataModel model = generator.parseFromXml(xml);

        assertEquals("com.example", model.groupId());
        assertEquals("my-lib", model.artifactId());
        assertEquals("1.0-SNAPSHOT", model.version());
        assertNotNull(model.versioning().snapshot());
        assertEquals("20260328.120000", model.versioning().snapshot().timestamp());
        assertEquals(3, model.versioning().snapshot().buildNumber());
        assertNotNull(model.versioning().snapshotVersions());
        assertEquals(1, model.versioning().snapshotVersions().size());
        assertEquals("jar", model.versioning().snapshotVersions().getFirst().extension());
    }

    @Test
    void generateSnapshotMetadata_nonSnapshotVersion_throwsException() {
        assertThrows(
                IllegalArgumentException.class,
                () -> generator.generateSnapshotMetadata(REPO, "com.example", "lib", "1.0"));
    }

    /** Maven asks for the names in here, and Gradle for the one it makes from the timestamp. */
    @Test
    void generateSnapshotMetadata_uploadedByHand_namesTheFilesThatAreThere() {
        String xml = snapshotMetadata(
                file("snap-lib-1.0-SNAPSHOT.jar", 1),
                file("snap-lib-1.0-SNAPSHOT.pom", 1),
                file("snap-lib-1.0-SNAPSHOT-linux.tar.gz", 1));

        assertEquals(List.of("null jar 1.0-SNAPSHOT", "null pom 1.0-SNAPSHOT", "linux tar.gz 1.0-SNAPSHOT"), files(xml));
        assertTrue(xml.contains("<version>1.0-SNAPSHOT</version>"));
        assertTrue(xml.contains("<buildNumber>1</buildNumber>"));
        assertFalse(xml.contains("<timestamp>"), "Gradle would look for files with that name");
    }

    @Test
    void generateSnapshotMetadata_newestFileOfEachKind() {
        String xml = snapshotMetadata(
                file("snap-lib-1.0-20260328.120000-3.jar", 3),
                file("snap-lib-1.0-20260328.120000-3-sources.jar", 3),
                file("snap-lib-1.0-SNAPSHOT.jar", 2),
                file("snap-lib-1.0-20260327.120000-2.jar", 1),
                file("something-else.txt", 9));

        assertEquals(List.of("null jar 1.0-20260328.120000-3", "sources jar 1.0-20260328.120000-3"), files(xml));
        assertTrue(xml.contains("<timestamp>20260328.120000</timestamp>"));
        assertTrue(xml.contains("<buildNumber>3</buildNumber>"));

        String afterUpload = snapshotMetadata(
                file("snap-lib-1.0-20260328.120000-3.jar", 1),
                file("snap-lib-1.0-SNAPSHOT.jar", 2));

        assertEquals(List.of("null jar 1.0-SNAPSHOT"), files(afterUpload));
        assertFalse(afterUpload.contains("<timestamp>"));
        assertTrue(afterUpload.contains("<buildNumber>3</buildNumber>"), "mvn deploy goes on with 4");
    }

    private String snapshotMetadata(AssetEntity... assets) {
        when(componentJpaRepository.findByRepositoryIdAndNamespaceAndNameAndVersion(
                        REPO_ID, "com.example", "snap-lib", "1.0-SNAPSHOT"))
                .thenReturn(Optional.of(createComponent("com.example", "snap-lib", "1.0-SNAPSHOT")));
        when(assetJpaRepository.findByComponentId(any(), any())).thenReturn(new PageImpl<>(List.of(assets)));
        return generator.generateSnapshotMetadata(REPO, "com.example", "snap-lib", "1.0-SNAPSHOT");
    }

    private static AssetEntity file(String name, int storedAt) {
        var asset = new AssetEntity();
        asset.setPath("com/example/snap-lib/1.0-SNAPSHOT/" + name);
        asset.setLastModified(Instant.EPOCH.plusSeconds(storedAt));
        return asset;
    }

    private List<String> files(String xml) {
        return generator.parseFromXml(xml).versioning().snapshotVersions().stream()
                .map(file -> file.classifier() + " " + file.extension() + " " + file.value())
                .toList();
    }

    @Test
    void plugins_surviveParsingAndWriting() {
        var model = new MavenMetadataModel(null, null, null, null,
                List.of(new MavenMetadataModel.Plugin("Versions", "versions", "versions-maven-plugin")));

        assertEquals(model, generator.parseFromXml(generator.serializeToXml(model)));
    }

    private String recordedPath() {
        ArgumentCaptor<AssetUpload> upload = ArgumentCaptor.forClass(AssetUpload.class);
        verify(assetStore).record(upload.capture());
        return upload.getValue().path();
    }

    private ComponentEntity createComponent(String namespace, String name, String version) {
        var entity = new ComponentEntity();
        entity.setId(UUID.randomUUID());
        entity.setRepositoryId(REPO_ID);
        entity.setFormat("maven2");
        entity.setNamespace(namespace);
        entity.setName(name);
        entity.setVersion(version);
        entity.setCreatedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());
        return entity;
    }
}
