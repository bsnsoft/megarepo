package de.bsnsoft.megarepo.format.npm.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.NpmDistTagJpaRepository;
import de.bsnsoft.megarepo.format.npm.scope.ScopedPackageResolver;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader;
import de.bsnsoft.megarepo.format.npm.upload.TestTarball;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NpmPackageMetadataBuilderTest {

    @Mock
    private ComponentJpaRepository componentRepository;

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private NpmDistTagJpaRepository distTagRepository;

    @Mock
    private BlobStoreManager blobStoreManager;

    @Mock
    private BlobStore blobStore;

    private NpmPackageMetadataBuilder builder;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final String REPOSITORY_URL = "http://localhost:8080/repository/npm-hosted/";
    private static final RepositoryConfig REPO_CONFIG = new RepositoryConfig(
            REPO_ID, "npm-hosted", "npm", RepositoryType.HOSTED, true, "default", Map.of());
    private static final Map<String, Object> MANIFEST = Map.of(
            "name", "pkg",
            "dependencies", Map.of("dep", "^1.0.0"),
            "bin", Map.of("pkg", "cli.js"),
            "scripts", Map.of("test", "x"),
            "hasInstallScript", true,
            "homepage", "https://example.com");

    @BeforeEach
    void setUp() {
        builder = new NpmPackageMetadataBuilder(
                new NpmHostedPackages(componentRepository, assetRepository, new ScopedPackageResolver()),
                new NpmManifestBackfill(
                        componentRepository, assetRepository, blobStoreManager, new NpmTarballReader()),
                new NpmDistTags(distTagRepository));
    }

    @Test
    void buildMetadata_containsTheWholeManifestAndItsOwnDist() throws IOException {
        givenVersions("pkg", version("pkg", "1.0.0", Map.of("manifest", MANIFEST)));

        JsonNode json = document("pkg", false);

        JsonNode version = json.at("/versions/1.0.0");
        assertEquals("^1.0.0", version.at("/dependencies/dep").asText());
        assertEquals("cli.js", version.at("/bin/pkg").asText());
        assertEquals("x", version.at("/scripts/test").asText());
        assertTrue(version.at("/hasInstallScript").asBoolean());
        assertEquals("pkg@1.0.0", version.at("/_id").asText());
        assertEquals("abc123sha1", version.at("/dist/shasum").asText());
        assertEquals("http://localhost:8080/repository/npm-hosted/-/pkg-1.0.0.tgz",
                version.at("/dist/tarball").asText());
        assertEquals("1.0.0", json.at("/dist-tags/latest").asText());
        assertEquals("https://example.com", json.at("/homepage").asText());
        assertTrue(json.at("/time").has("created") && json.at("/time").has("1.0.0"));
        assertFalse(json.at("/_rev").asText().isEmpty());
    }

    @Test
    void buildMetadata_abbreviated_leavesOutWhatAnInstallationDoesNotNeed() throws IOException {
        givenVersions("pkg", version("pkg", "1.0.0", Map.of("manifest", MANIFEST, "deprecated", "old")));

        JsonNode json = document("pkg", true);

        JsonNode version = json.at("/versions/1.0.0");
        assertEquals("^1.0.0", version.at("/dependencies/dep").asText());
        assertEquals("old", version.at("/deprecated").asText());
        assertTrue(version.at("/hasInstallScript").asBoolean());
        assertTrue(version.has("dist"));
        assertFalse(version.has("scripts") || version.has("homepage") || version.has("_id"));
        assertEquals(List.of("name", "modified", "dist-tags", "versions"),
                json.properties().stream().map(Map.Entry::getKey).toList());
    }

    @Test
    void buildMetadata_versionPublishedBeforeManifestsWereStored_readsItFromTheTarballOnce() throws IOException {
        ComponentEntity component = version("pkg", "1.0.0", Map.of("description", "from publish"));
        givenVersions("pkg", component);
        givenTarball(TestTarball.withPackageJson("""
                {"name":"pkg","version":"1.0.0","dependencies":{"dep":"^2.0.0"},"bin":"cli.js"}
                """));

        assertEquals("^2.0.0", document("pkg", true).at("/versions/1.0.0/dependencies/dep").asText());
        assertEquals("cli.js", document("pkg", false).at("/versions/1.0.0/bin/pkg").asText());

        verify(blobStore).get(any()); // once for both documents
        verify(componentRepository).addAttributesIfAbsent(
                eq(component.getId()), eq("manifest"), contains("\"dep\":\"^2.0.0\""));
    }

    @Test
    void buildMetadata_unreadableTarball_isServedAsBeforeAndRemembered() throws IOException {
        ComponentEntity broken = version("pkg", "1.0.0", Map.of("description", "from publish"));
        givenVersions("pkg", broken, version("pkg", "1.1.0", Map.of("manifest", MANIFEST)));
        givenTarball("not a tarball".getBytes());

        JsonNode json = document("pkg", false);
        document("pkg", false);

        assertEquals("from publish", json.at("/versions/1.0.0/description").asText());
        assertEquals("abc123sha1", json.at("/versions/1.0.0/dist/shasum").asText());
        assertEquals("^1.0.0", json.at("/versions/1.1.0/dependencies/dep").asText());
        verify(blobStore).get(any());
        verify(componentRepository).addAttributesIfAbsent(
                eq(broken.getId()), eq("manifest"), contains("manifestError"));
    }

    @Test
    void buildMetadata_unreachableBlobStore_isTriedAgain() throws IOException {
        givenVersions("pkg", version("pkg", "1.0.0", Map.of()));
        when(blobStoreManager.get("default"))
                .thenThrow(new IllegalStateException("not mounted"))
                .thenReturn(blobStore);
        when(blobStore.get(any())).thenAnswer(call -> blob(TestTarball.withPackageJson(
                "{\"dependencies\":{\"dep\":\"^2.0.0\"}}")));

        assertTrue(document("pkg", false).at("/versions/1.0.0/dependencies").isMissingNode());
        verify(componentRepository, never()).addAttributesIfAbsent(any(), any(), any());
        assertEquals("^2.0.0", document("pkg", false).at("/versions/1.0.0/dependencies/dep").asText());
    }

    @Test
    void buildMetadata_versionWithoutTarball_isNotOffered() throws IOException {
        ComponentEntity kept = version("pkg", "1.0.0", Map.of("manifest", MANIFEST));
        ComponentEntity gone = version("pkg", "2.0.0", Map.of("manifest", MANIFEST));
        when(componentRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, null, "pkg"))
                .thenReturn(List.of(kept, gone));
        when(assetRepository.findByRepositoryIdAndPathIn(
                        REPO_ID, List.of("-/pkg-1.0.0.tgz", "-/pkg-2.0.0.tgz")))
                .thenReturn(List.of(asset(kept, "-/pkg-1.0.0.tgz")));

        JsonNode json = document("pkg", false);

        assertFalse(json.at("/versions").has("2.0.0"));
        assertEquals("1.0.0", json.at("/dist-tags/latest").asText());
    }

    @Test
    void buildMetadata_scopedPackage_usesCorrectNamespaceAndPaths() throws IOException {
        ComponentEntity component = version("core", "17.0.0", Map.of("manifest", MANIFEST));
        when(componentRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, "@angular", "core"))
                .thenReturn(List.of(component));
        when(assetRepository.findByRepositoryIdAndPathIn(REPO_ID, List.of("@angular/core/-/core-17.0.0.tgz")))
                .thenReturn(List.of(asset(component, "@angular/core/-/core-17.0.0.tgz")));

        JsonNode json = document("@angular/core", false);

        assertEquals("@angular/core", json.get("name").asText());
        assertEquals("@angular/core", json.at("/versions/17.0.0/name").asText());
        assertEquals("http://localhost:8080/repository/npm-hosted/@angular/core/-/core-17.0.0.tgz",
                json.at("/versions/17.0.0/dist/tarball").asText());
    }

    @Test
    void buildMetadata_noComponents_returnsNotFound() {
        when(componentRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, null, "nonexistent"))
                .thenReturn(List.of());

        var response = builder.buildMetadata(REPO_CONFIG, "nonexistent", REPOSITORY_URL, false);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    private JsonNode document(String packageName, boolean abbreviated) throws IOException {
        var response = builder.buildMetadata(REPO_CONFIG, packageName, REPOSITORY_URL, abbreviated);
        ContentResponse content = assertInstanceOf(ContentResponse.class, response);
        assertEquals(abbreviated ? "application/vnd.npm.install-v1+json" : "application/json",
                content.contentType());
        assertEquals("Accept", content.headers().get("Vary"));
        return objectMapper.readTree(content.content().readAllBytes());
    }

    private void givenVersions(String name, ComponentEntity... components) {
        when(componentRepository.findByRepositoryIdAndNamespaceAndName(REPO_ID, null, name))
                .thenReturn(List.of(components));
        when(assetRepository.findByRepositoryIdAndPathIn(eq(REPO_ID), any()))
                .thenReturn(Stream.of(components)
                        .map(component -> asset(component, "-/" + name + "-" + component.getVersion() + ".tgz"))
                        .toList());
    }

    private void givenTarball(byte[] tarball) {
        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(blobStore.get(any())).thenAnswer(call -> blob(tarball));
    }

    private static Optional<Blob> blob(byte[] content) {
        return Optional.of(new Blob(new BlobRef("default", "blob"), new ByteArrayInputStream(content), null));
    }

    private static ComponentEntity version(String name, String version, Map<String, Object> attributes) {
        ComponentEntity component = new ComponentEntity();
        component.setId(UUID.randomUUID());
        component.setRepositoryId(REPO_ID);
        component.setFormat("npm");
        component.setName(name);
        component.setVersion(version);
        component.setAttributes(new java.util.HashMap<>(attributes));
        component.setCreatedAt(Instant.now());
        component.setUpdatedAt(Instant.now());
        return component;
    }

    private static AssetEntity asset(ComponentEntity component, String path) {
        AssetEntity asset = new AssetEntity();
        asset.setId(UUID.randomUUID());
        asset.setRepositoryId(REPO_ID);
        asset.setComponentId(component.getId());
        asset.setPath(path);
        asset.setBlobRef("default@blob");
        asset.setChecksumSha1("abc123sha1");
        return asset;
    }
}
