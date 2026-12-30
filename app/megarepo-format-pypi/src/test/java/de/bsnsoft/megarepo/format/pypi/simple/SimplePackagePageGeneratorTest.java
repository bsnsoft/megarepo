package de.bsnsoft.megarepo.format.pypi.simple;

import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.pypi.naming.PythonNameNormalizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SimplePackagePageGeneratorTest {

    @Mock
    private ComponentJpaRepository componentRepository;

    @Mock
    private AssetJpaRepository assetRepository;

    private SimplePackagePageGenerator generator;

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final RepositoryConfig REPO = new RepositoryConfig(
            REPO_ID, "pypi-hosted", "pypi", RepositoryType.HOSTED, true, "default", Map.of());

    @BeforeEach
    void setUp() {
        generator = new SimplePackagePageGenerator(componentRepository, assetRepository, new PythonNameNormalizer());
    }

    @Test
    void generate_packageNotFound() {
        when(componentRepository.findNamesLike(REPO_ID, "^nonexistent$")).thenReturn(List.of());

        var response = generator.generate(REPO, "nonexistent");
        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void generate_packageWithVersions() throws IOException {
        when(componentRepository.findNamesLike(REPO_ID, "^requests$")).thenReturn(List.of("requests"));
        when(assetRepository.findByComponentNames(REPO_ID, List.of("requests"))).thenReturn(List.of(
                createAsset("packages/requests-2.28.0.tar.gz", "abc123"),
                createAsset("packages/requests-2.29.0.tar.gz", "def456")));

        var response = generator.generate(REPO, "requests");
        assertInstanceOf(ContentResponse.class, response);

        ContentResponse content = (ContentResponse) response;
        String html = new String(content.content().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(html.contains("<h1>Links for requests</h1>"));
        assertTrue(html.contains("packages/requests-2.28.0.tar.gz#sha256=abc123"));
        assertTrue(html.contains("packages/requests-2.29.0.tar.gz#sha256=def456"));
        assertTrue(html.contains(">requests-2.28.0.tar.gz</a>"));
        assertTrue(html.contains(">requests-2.29.0.tar.gz</a>"));
    }

    @Test
    void generate_sha256InLinks() throws IOException {
        when(componentRepository.findNamesLike(REPO_ID, "^flask$"))
                .thenReturn(List.of("flask"));
        when(assetRepository.findByComponentNames(REPO_ID, List.of("flask")))
                .thenReturn(List.of(createAsset("packages/flask-2.3.2.tar.gz", "sha256hash")));

        var response = generator.generate(REPO, "flask");
        ContentResponse content = (ContentResponse) response;
        String html = new String(content.content().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(html.contains("#sha256=sha256hash"));
    }

    @Test
    void generate_normalizedNameMatching() throws IOException {
        when(componentRepository.findNamesLike(REPO_ID, "^my[-_.]+package$"))
                .thenReturn(List.of("My_Package"));
        when(assetRepository.findByComponentNames(REPO_ID, List.of("My_Package")))
                .thenReturn(List.of(createAsset("packages/My_Package-1.0.0.tar.gz", "hash")));

        // Query with different casing/separators should still match via normalization
        var response = generator.generate(REPO, "my-package");
        assertInstanceOf(ContentResponse.class, response);
    }

    @Test
    void generate_assetWithoutSha256() throws IOException {
        when(componentRepository.findNamesLike(REPO_ID, "^simple[-_.]+lib$"))
                .thenReturn(List.of("simple-lib"));
        when(assetRepository.findByComponentNames(REPO_ID, List.of("simple-lib")))
                .thenReturn(List.of(createAsset("packages/simple-lib-0.1.tar.gz", null)));

        var response = generator.generate(REPO, "simple-lib");
        ContentResponse content = (ContentResponse) response;
        String html = new String(content.content().readAllBytes(), StandardCharsets.UTF_8);

        // No hash fragment when sha256 is null
        assertTrue(html.contains("href=\"../../packages/simple-lib-0.1.tar.gz\""));
        assertTrue(!html.contains("#sha256="));
    }

    private AssetEntity createAsset(String path, String sha256) {
        var asset = new AssetEntity();
        asset.setId(UUID.randomUUID());
        asset.setRepositoryId(REPO_ID);
        asset.setFormat("pypi");
        asset.setPath(path);
        asset.setChecksumSha256(sha256);
        asset.setLastModified(Instant.now());
        asset.setCreatedAt(Instant.now());
        asset.setUpdatedAt(Instant.now());
        return asset;
    }
}
