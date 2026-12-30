package de.bsnsoft.megarepo.format.maven;

import de.bsnsoft.megarepo.core.format.ComponentUpload;
import de.bsnsoft.megarepo.core.format.ComponentUpload.UploadFile;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.maven.checksum.ChecksumFileHandler;
import de.bsnsoft.megarepo.format.maven.metadata.HostedMetadata;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataGenerator;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataMerger;
import de.bsnsoft.megarepo.format.maven.policy.LayoutValidator;
import de.bsnsoft.megarepo.format.maven.policy.VersionPolicyEnforcer;
import de.bsnsoft.megarepo.format.maven.pom.PomParser;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MavenUploadHandlerTest {

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final RepositoryConfig REPO = new RepositoryConfig(
            REPO_ID, "maven-releases", "maven2", RepositoryType.HOSTED, true, "default", Map.of());

    @Mock
    private AssetStore assetStore;

    @Mock
    private MavenMetadataGenerator metadataGenerator;

    @Captor
    private ArgumentCaptor<List<AssetUpload>> uploads;

    private MavenUploadHandler handler;

    @BeforeEach
    void setUp() {
        var requestHandler = new MavenRequestHandler(
                mock(AssetJpaRepository.class), assetStore, new MavenCoordinateExtractor(),
                mock(ChecksumFileHandler.class), new VersionPolicyEnforcer(), new LayoutValidator(),
                mock(MavenMetadataMerger.class), metadataGenerator,
                new HostedMetadata(mock(ComponentJpaRepository.class)));
        handler = new MavenUploadHandler(requestHandler, assetStore, metadataGenerator, new PomParser());
        lenient().when(assetStore.store(uploads.capture(), any())).thenReturn(new CreatedResponse("first", Map.of()));
    }

    private List<String> storedPaths() {
        return uploads.getValue().stream().map(AssetUpload::path).toList();
    }

    private static UploadFile file(String fieldName, String filename, byte[] content) {
        return new UploadFile(
                fieldName,
                filename,
                "application/octet-stream",
                () -> new ByteArrayInputStream(content),
                content.length);
    }

    private static ComponentUpload upload(Map<String, String> fields, UploadFile... files) {
        return new ComponentUpload(fields, List.of(files), "admin", "127.0.0.1");
    }

    @Test
    void upload_jarWithCoordinates_storesAtMavenPathAndRegeneratesMetadata() {
        var result = handler.handleUpload(
                REPO,
                upload(
                        Map.of("groupId", "com.example", "artifactId", "my-lib", "version", "1.0.0"),
                        file("asset0", "my-lib-1.0.0.jar", new byte[] {1, 2, 3})));

        assertInstanceOf(CreatedResponse.class, result);
        assertEquals("com/example/my-lib/1.0.0/my-lib-1.0.0.jar", ((CreatedResponse) result).path());

        assertEquals(List.of("com/example/my-lib/1.0.0/my-lib-1.0.0.jar"), storedPaths());
        // metadata is regenerated server-side — a maven client would have uploaded it itself
        verify(metadataGenerator).generateMetadata(REPO, "com.example", "my-lib");
        verify(metadataGenerator, never())
                .generateSnapshotMetadata(any(), anyString(), anyString(), anyString());
    }

    @Test
    void upload_withClassifierAndExplicitExtension_buildsClassifierPath() {
        var result = handler.handleUpload(
                REPO,
                upload(
                        Map.of(
                                "groupId", "com.example",
                                "artifactId", "my-lib",
                                "version", "1.0.0",
                                "asset0.classifier", "sources",
                                "asset0.extension", "jar"),
                        file("asset0", "whatever.bin", new byte[] {1})));

        assertInstanceOf(CreatedResponse.class, result);
        assertEquals(List.of("com/example/my-lib/1.0.0/my-lib-1.0.0-sources.jar"), storedPaths());
    }

    @Test
    void upload_pomOnly_derivesCoordinatesFromPom() {
        byte[] pom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>org.acme</groupId>
                  <artifactId>widget</artifactId>
                  <version>2.5</version>
                </project>
                """.getBytes(StandardCharsets.UTF_8);

        var result = handler.handleUpload(REPO, upload(Map.of(), file("asset0", "widget-2.5.pom", pom)));

        assertInstanceOf(CreatedResponse.class, result);
        assertEquals(List.of("org/acme/widget/2.5/widget-2.5.pom"), storedPaths());
        verify(metadataGenerator).generateMetadata(REPO, "org.acme", "widget");
    }

    @Test
    void upload_generatePom_storesGeneratedPomAlongsideJar() {
        var result = handler.handleUpload(
                REPO,
                upload(
                        Map.of(
                                "groupId", "com.example",
                                "artifactId", "my-lib",
                                "version", "1.0.0",
                                "generatePom", "true"),
                        file("asset0", "my-lib-1.0.0.jar", new byte[] {1})));

        assertInstanceOf(CreatedResponse.class, result);

        assertEquals(
                List.of("com/example/my-lib/1.0.0/my-lib-1.0.0.jar", "com/example/my-lib/1.0.0/my-lib-1.0.0.pom"),
                storedPaths());
    }

    @Test
    void upload_snapshotVersion_regeneratesSnapshotMetadata() {
        var result = handler.handleUpload(
                REPO,
                upload(
                        Map.of("groupId", "com.example", "artifactId", "my-lib", "version", "1.1-SNAPSHOT"),
                        file("asset0", "my-lib-1.1-SNAPSHOT.jar", new byte[] {1})));

        assertInstanceOf(CreatedResponse.class, result);
        verify(metadataGenerator).generateMetadata(REPO, "com.example", "my-lib");
        verify(metadataGenerator)
                .generateSnapshotMetadata(REPO, "com.example", "my-lib", "1.1-SNAPSHOT");
    }

    @Test
    void upload_missingCoordinatesWithoutPom_returnsError() {
        var result = handler.handleUpload(REPO, upload(Map.of(), file("asset0", "my-lib-1.0.0.jar", new byte[] {1})));

        assertInstanceOf(ErrorResponse.class, result);
        assertEquals(400, ((ErrorResponse) result).statusCode());
        verifyNoInteractions(metadataGenerator);
    }

    @Test
    void upload_noFiles_returnsError() {
        var result = handler.handleUpload(REPO, upload(Map.of("groupId", "g", "artifactId", "a", "version", "1")));

        assertInstanceOf(ErrorResponse.class, result);
    }

    @Test
    void upload_invalidCoordinates_returnsError() {
        var result = handler.handleUpload(
                REPO,
                upload(
                        Map.of("groupId", "com/../evil", "artifactId", "my-lib", "version", "1.0.0"),
                        file("asset0", "my-lib-1.0.0.jar", new byte[] {1})));

        assertInstanceOf(ErrorResponse.class, result);
        assertEquals(400, ((ErrorResponse) result).statusCode());
        verifyNoInteractions(metadataGenerator);
    }

    @Test
    void upload_storeFails_propagatesErrorAndSkipsMetadata() {
        when(assetStore.store(any(), any())).thenReturn(new ErrorResponse(400, "read only"));

        FormatResponse result = handler.handleUpload(
                REPO,
                upload(
                        Map.of("groupId", "com.example", "artifactId", "my-lib", "version", "1.0.0"),
                        file("asset0", "my-lib-1.0.0.jar", new byte[] {1})));

        assertInstanceOf(ErrorResponse.class, result);
        verifyNoInteractions(metadataGenerator);
    }

    @Test
    void upload_violatingTheVersionPolicy_storesNothing() {
        var releasesOnly = new RepositoryConfig(
                REPO_ID, "maven-releases", "maven2", RepositoryType.HOSTED, true, "default",
                Map.of("maven", Map.of("versionPolicy", "RELEASE")));

        FormatResponse result = handler.handleUpload(
                releasesOnly,
                upload(
                        Map.of("groupId", "com.example", "artifactId", "my-lib", "version", "1.0-SNAPSHOT"),
                        file("asset0", "my-lib-1.0-SNAPSHOT.jar", new byte[] {1})));

        assertEquals(400, assertInstanceOf(ErrorResponse.class, result).statusCode());
        verifyNoInteractions(assetStore, metadataGenerator);
    }
}
