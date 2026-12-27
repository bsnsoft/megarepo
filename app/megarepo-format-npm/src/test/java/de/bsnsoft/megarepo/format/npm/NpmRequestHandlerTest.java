package de.bsnsoft.megarepo.format.npm;

import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.npm.proxy.NpmProxyUrlRewriter;
import de.bsnsoft.megarepo.format.npm.publish.NpmPublishHandler;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMaintenance;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMetadataBuilder;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NpmRequestHandlerTest {

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private BlobStoreManager blobStoreManager;

    @Mock
    private NpmPackageMetadataBuilder metadataBuilder;

    @Mock
    private NpmPublishHandler publishHandler;

    @Mock
    private BlobStore blobStore;

    @Mock
    private HttpServletRequest request;

    @Mock
    private NpmPackageMaintenance maintenance;

    private NpmRequestHandler handler;

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final String BLOB_STORE_NAME = "default";
    private static final RepositoryConfig REPO_CONFIG = new RepositoryConfig(
            REPO_ID, "npm-hosted", "npm", RepositoryType.HOSTED, true, BLOB_STORE_NAME, Map.of());

    @BeforeEach
    void setUp() {
        NpmCoordinateExtractor extractor = new NpmCoordinateExtractor();
        handler = new NpmRequestHandler(
                assetRepository,
                blobStoreManager,
                metadataBuilder,
                publishHandler,
                maintenance,
                extractor,
                new NpmProxyUrlRewriter());
    }

    @Test
    void handleHostedGet_tarball_looksUpAsset() {
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "-/lodash-4.17.21.tgz"))
                .thenReturn(Optional.empty());

        var response = handler.handleHostedGet(REPO_CONFIG, "-/lodash-4.17.21.tgz", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleHostedGet_tarballFound_returnsContent() {
        AssetEntity asset = createAssetEntity("-/lodash-4.17.21.tgz", "default@blob-123");
        BlobRef blobRef = new BlobRef("default", "blob-123");
        BlobProperties props = new BlobProperties(
                1024L, "application/gzip", Map.of("sha1", "abc123"), Instant.now(), Map.of());
        Blob blob = new Blob(blobRef, new ByteArrayInputStream(new byte[1024]), props);

        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "-/lodash-4.17.21.tgz"))
                .thenReturn(Optional.of(asset));
        when(blobStoreManager.get(BLOB_STORE_NAME)).thenReturn(blobStore);
        when(blobStore.get(any(BlobRef.class))).thenReturn(Optional.of(blob));

        var response = handler.handleHostedGet(REPO_CONFIG, "-/lodash-4.17.21.tgz", request);

        assertInstanceOf(ContentResponse.class, response);
        ContentResponse content = (ContentResponse) response;
        assertEquals("application/gzip", content.contentType());
        assertEquals(1024L, content.contentLength());
    }

    @Test
    void handleHostedGet_metadataPath_delegatesToBuilder() {
        when(request.getScheme()).thenReturn("http");
        when(request.getServerName()).thenReturn("localhost");
        when(request.getServerPort()).thenReturn(8080);
        when(request.getHeader("X-Forwarded-Proto")).thenReturn(null);
        when(request.getHeader("X-Forwarded-Host")).thenReturn(null);

        ContentResponse metadataResponse = new ContentResponse(
                new ByteArrayInputStream("{}".getBytes()), "application/json", 2, Map.of(), Map.of());
        when(metadataBuilder.buildMetadata(REPO_CONFIG, "lodash", "http://localhost:8080/repository/npm-hosted/", false))
                .thenReturn(metadataResponse);

        var response = handler.handleHostedGet(REPO_CONFIG, "lodash", request);

        assertInstanceOf(ContentResponse.class, response);
        assertEquals("application/json", ((ContentResponse) response).contentType());
    }

    @Test
    void handleHostedGet_abbreviatedDocument_isNegotiatedByAcceptHeader() {
        when(request.getScheme()).thenReturn("http");
        when(request.getServerName()).thenReturn("localhost");
        when(request.getServerPort()).thenReturn(80);
        when(request.getHeader("X-Forwarded-Proto")).thenReturn(null);
        when(request.getHeader("X-Forwarded-Host")).thenReturn(null);
        when(request.getHeader("Accept"))
                .thenReturn("application/vnd.npm.install-v1+json; q=1.0, application/json; q=0.8, */*");

        handler.handleHostedGet(REPO_CONFIG, "lodash", request);

        verify(metadataBuilder).buildMetadata(REPO_CONFIG, "lodash", "http://localhost/repository/npm-hosted/", true);
    }

    @Test
    void handleHostedGet_distTags() {
        handler.handleHostedGet(REPO_CONFIG, "-/package/lodash/dist-tags", request);
        handler.handleHostedGet(REPO_CONFIG, "-/package/@acme/tool/dist-tags", request);

        verify(maintenance).listDistTags(REPO_CONFIG, "lodash");
        verify(maintenance).listDistTags(REPO_CONFIG, "@acme/tool");
    }

    @Test
    void handleHostedPut_distTag_decodesTheTag() {
        handler.handleHostedPut(REPO_CONFIG, "-/package/@acme/tool/dist-tags/next%2B1", request);

        verify(maintenance).setDistTag(REPO_CONFIG, "@acme/tool", "next+1", request);
    }

    @Test
    void handleHostedPut_revisionPath_namesThePackageBeforeIt() {
        handler.handleHostedPut(REPO_CONFIG, "@acme/tool/-rev/3-abc", request);
        handler.handleHostedPut(REPO_CONFIG, "lodash/-rev/3-abc", request);

        verify(publishHandler).handlePublish(REPO_CONFIG, "@acme/tool", request);
        verify(publishHandler).handlePublish(REPO_CONFIG, "lodash", request);
    }

    @Test
    void handleHostedDelete_tarball_removesTheVersion() {
        handler.handleHostedDelete(REPO_CONFIG, "-/lodash-4.17.21.tgz", request);
        handler.handleHostedDelete(REPO_CONFIG, "@acme/tool/-/tool-1.0.0.tgz/-rev/3-abc", request);

        verify(maintenance).unpublishVersion(REPO_CONFIG, "-/lodash-4.17.21.tgz");
        verify(maintenance).unpublishVersion(REPO_CONFIG, "@acme/tool/-/tool-1.0.0.tgz");
    }

    @Test
    void handleHostedDelete_package_needsTheRevision() {
        handler.handleHostedDelete(REPO_CONFIG, "@acme/tool/-rev/3-abc", request);
        handler.handleHostedDelete(REPO_CONFIG, "lodash", request);

        verify(maintenance).unpublish(REPO_CONFIG, "@acme/tool", "3-abc");
        // Without a revision this is an asset path like any other, and there is no such asset.
        verify(maintenance).unpublishVersion(REPO_CONFIG, "lodash");
        verifyNoMoreInteractions(maintenance);
    }

    @Test
    void handleHostedDelete_distTag() {
        handler.handleHostedDelete(REPO_CONFIG, "-/package/lodash/dist-tags/beta", request);

        verify(maintenance).removeDistTag(REPO_CONFIG, "lodash", "beta");
    }

    @Test
    void isMetadataPath_tarballPath_returnsFalse() {
        assertFalse(handler.isMetadataPath("-/lodash-4.17.21.tgz"));
        assertFalse(handler.isMetadataPath("@scope/pkg/-/pkg-1.0.0.tgz"));
    }

    @Test
    void packumentsAreAnsweredByTheFirstMemberOfAGroup() {
        assertTrue(handler.isFirstHitMetadata("lodash"));
        assertTrue(handler.isFirstHitMetadata("@scope/pkg"));
    }

    @Test
    void isMetadataPath_packageName_returnsTrue() {
        assertTrue(handler.isMetadataPath("lodash"));
        assertTrue(handler.isMetadataPath("@scope/package"));
    }

    @Test
    void mergeMetadata_returnsEmpty() {
        assertTrue(handler.mergeMetadata(REPO_CONFIG, "lodash", java.util.List.of()).isEmpty());
    }

    @Test
    void extractPackageName_simplePackage() {
        assertEquals("lodash", handler.extractPackageName("lodash"));
    }

    @Test
    void extractPackageName_scopedPackage() {
        assertEquals("@scope/package", handler.extractPackageName("@scope/package"));
    }

    @Test
    void extractPackageName_nullOrBlank() {
        assertEquals(null, handler.extractPackageName(null));
        assertEquals(null, handler.extractPackageName(""));
        assertEquals(null, handler.extractPackageName("   "));
    }

    @Test
    void extractPackageName_tarballPath_returnsNull() {
        assertEquals(null, handler.extractPackageName("-/lodash-1.0.0.tgz"));
    }

    @Test
    void handleProxyGet_noCache_returnsNotFound() {
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "-/lodash-4.17.21.tgz"))
                .thenReturn(Optional.empty());

        var response = handler.handleProxyGet(REPO_CONFIG, "-/lodash-4.17.21.tgz", request);

        // Without proxyFetchService, falls back to lookupAsset
        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleGroupGet_noCache_returnsNotFound() {
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "-/lodash-4.17.21.tgz"))
                .thenReturn(Optional.empty());

        var response = handler.handleGroupGet(REPO_CONFIG, "-/lodash-4.17.21.tgz", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    private AssetEntity createAssetEntity(String path, String blobRefStr) {
        AssetEntity asset = new AssetEntity();
        asset.setId(UUID.randomUUID());
        asset.setRepositoryId(REPO_ID);
        asset.setPath(path);
        asset.setFormat("npm");
        asset.setBlobRef(blobRefStr);
        asset.setContentType("application/gzip");
        asset.setSize(1024L);
        asset.setChecksumSha1("abc123sha1");
        asset.setLastModified(Instant.now());
        asset.setCreatedAt(Instant.now());
        asset.setUpdatedAt(Instant.now());
        return asset;
    }
}
