package de.bsnsoft.megarepo.format.maven;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.maven.checksum.ChecksumFileHandler;
import de.bsnsoft.megarepo.format.maven.metadata.HostedMetadata;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataGenerator;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataMerger;
import de.bsnsoft.megarepo.format.maven.policy.LayoutValidator;
import de.bsnsoft.megarepo.format.maven.policy.VersionPolicyEnforcer;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MavenRequestHandlerTest {

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private AssetStore assetStore;

    @Mock
    private ChecksumFileHandler checksumFileHandler;

    @Mock
    private MavenMetadataMerger metadataMerger;

    @Mock
    private MavenMetadataGenerator metadataGenerator;

    @Mock
    private HttpServletRequest request;

    private MavenRequestHandler handler;

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final String BLOB_STORE_NAME = "default";
    private static final RepositoryConfig HOSTED_REPO = new RepositoryConfig(
            REPO_ID, "maven-releases", "maven2", RepositoryType.HOSTED, true, BLOB_STORE_NAME, Map.of());
    private static final RepositoryConfig SNAPSHOT_REPO = new RepositoryConfig(
            REPO_ID,
            "maven-snapshots",
            "maven2",
            RepositoryType.HOSTED,
            true,
            BLOB_STORE_NAME,
            Map.of("maven", Map.of("versionPolicy", "SNAPSHOT")));

    @BeforeEach
    void setUp() {
        MavenCoordinateExtractor extractor = new MavenCoordinateExtractor();
        VersionPolicyEnforcer policyEnforcer = new VersionPolicyEnforcer();
        LayoutValidator layoutValidator = new LayoutValidator();
        handler = new MavenRequestHandler(
                assetRepository, assetStore, extractor, checksumFileHandler,
                policyEnforcer, layoutValidator, metadataMerger, metadataGenerator,
                new HostedMetadata(mock(ComponentJpaRepository.class)));
    }

    // --- GET tests ---

    @Test
    void handleHostedGet_assetNotFound_returnsNotFound() {
        when(checksumFileHandler.isChecksumPath("com/example/app/1.0/app-1.0.jar")).thenReturn(false);
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "com/example/app/1.0/app-1.0.jar"))
                .thenReturn(Optional.empty());

        var response = handler.handleHostedGet(HOSTED_REPO, "com/example/app/1.0/app-1.0.jar", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleHostedGet_assetFound_isServedFromTheStore() {
        AssetEntity asset = new AssetEntity();
        when(checksumFileHandler.isChecksumPath(JAR)).thenReturn(false);
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, JAR)).thenReturn(Optional.of(asset));
        when(assetStore.serve(asset)).thenReturn(CONTENT);

        assertSame(CONTENT, handler.handleHostedGet(HOSTED_REPO, JAR, request));
    }

    @Test
    void handleHostedGet_checksumPath_delegatesToChecksumHandler() {
        String path = "com/example/app/1.0/app-1.0.jar.sha1";
        ContentResponse checksumResponse = new ContentResponse(
                new ByteArrayInputStream("abc123".getBytes()), "text/plain", 6, Map.of(), Map.of());

        when(checksumFileHandler.isChecksumPath(path)).thenReturn(true);
        when(checksumFileHandler.handleChecksumRequest(REPO_ID, path)).thenReturn(checksumResponse);

        var response = handler.handleHostedGet(HOSTED_REPO, path, request);

        assertInstanceOf(ContentResponse.class, response);
        verify(assetRepository, never()).findByRepositoryIdAndPath(any(), any());
    }

    // --- PUT tests ---

    @Test
    void handleHostedPut_storesTheFileOfAVersion() throws IOException {
        AssetUpload upload = put(HOSTED_REPO, JAR);

        assertEquals(JAR, upload.path());
        assertEquals("com.example", upload.component().namespace());
        assertEquals("app", upload.component().name());
        assertEquals("1.0", upload.component().version());
    }

    @Test
    void handleHostedPut_checksumUpload_doesNotStoreBlob() {
        String path = "com/example/app/1.0/app-1.0.jar.sha1";

        when(checksumFileHandler.isChecksumPath(path)).thenReturn(true);

        var response = handler.handleHostedPut(HOSTED_REPO, path, request);

        // Checksum uploads are accepted silently (Maven clients upload them)
        // but should NOT be stored as blobs.
        assertInstanceOf(CreatedResponse.class, response);
        verifyNoInteractions(assetStore);
    }

    /** Maven clients deploy it, and it lists all versions. */
    @Test
    void handleHostedPut_metadataBelongsToNoVersion() throws IOException {
        AssetUpload upload = put(HOSTED_REPO, "com/example/app/maven-metadata.xml");

        assertEquals("com/example/app/maven-metadata.xml", upload.path());
        assertNull(upload.component());
    }

    @Test
    void handleHostedPut_wrongVersionPolicy_isRefused() throws IOException {
        when(request.getInputStream()).thenReturn(createServletInputStream(new byte[1]));

        var response = handler.handleHostedPut(SNAPSHOT_REPO, JAR, request);

        assertEquals(400, assertInstanceOf(ErrorResponse.class, response).statusCode());
        verifyNoInteractions(assetStore);
    }

    private AssetUpload put(RepositoryConfig repo, String path) throws IOException {
        when(request.getInputStream()).thenReturn(createServletInputStream(new byte[1]));
        var created = new CreatedResponse(path, Map.of());
        ArgumentCaptor<AssetUpload> upload = ArgumentCaptor.forClass(AssetUpload.class);
        when(assetStore.store(upload.capture())).thenReturn(created);

        assertSame(created, handler.handleHostedPut(repo, path, request));
        return upload.getValue();
    }

    // --- DELETE tests ---

    @Test
    void handleHostedDelete_assetNotFound_returnsNotFound() {
        var response = handler.handleHostedDelete(HOSTED_REPO, "com/example/app/1.0/app-1.0.jar", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleHostedDelete_assetFound_returnsContent() {
        when(assetStore.delete(REPO_ID, JAR)).thenReturn(true);

        assertInstanceOf(ContentResponse.class, handler.handleHostedDelete(HOSTED_REPO, JAR, request));
    }

    // --- Metadata path detection ---

    @Test
    void isMetadataPath_trueForMavenMetadata() {
        assertTrue(handler.isMetadataPath("com/example/app/maven-metadata.xml"));
    }

    @Test
    void isMetadataPath_trueForVersionedMetadata() {
        assertTrue(handler.isMetadataPath("com/example/app/1.0-SNAPSHOT/maven-metadata.xml"));
    }

    @Test
    void isMetadataPath_falseForJar() {
        assertFalse(handler.isMetadataPath("com/example/app/1.0/app-1.0.jar"));
    }

    @Test
    void isMetadataPath_falseForPom() {
        assertFalse(handler.isMetadataPath("com/example/app/1.0/app-1.0.pom"));
    }

    @Test
    void isMetadataPath_falseForMetadataChecksum() {
        // Checksum files for metadata should not be treated as metadata themselves
        assertFalse(handler.isMetadataPath("com/example/app/maven-metadata.xml.sha1"));
    }

    // --- Proxy / Group stubs ---

    @Test
    void handleProxyGet_localCacheMiss_returnsNotFound() {
        when(checksumFileHandler.isChecksumPath("com/example/app/1.0/app-1.0.jar")).thenReturn(false);
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "com/example/app/1.0/app-1.0.jar"))
                .thenReturn(Optional.empty());

        RepositoryConfig proxyRepo = new RepositoryConfig(
                REPO_ID,
                "maven-central-proxy",
                "maven2",
                RepositoryType.PROXY,
                true,
                BLOB_STORE_NAME,
                Map.of("remoteUrl", "https://repo1.maven.org/maven2/"));

        var response = handler.handleProxyGet(proxyRepo, "com/example/app/1.0/app-1.0.jar", request);

        // MVP: proxy just checks local cache, returns not found if missing
        assertInstanceOf(NotFoundResponse.class, response);
    }

    private static final String JAR = "com/example/app/1.0/app-1.0.jar";
    private static final ContentResponse CONTENT = new ContentResponse(
            InputStream.nullInputStream(), "application/java-archive", 1024, Map.of(), Map.of());
    private static final RepositoryConfig PROXY_REPO = new RepositoryConfig(
            REPO_ID, "maven-central-proxy", "maven2", RepositoryType.PROXY, true, BLOB_STORE_NAME,
            Map.of("proxy", Map.of("remoteUrl", "https://repo1.maven.org/maven2/", "contentMaxAge", 60)));

    /** The row says "cached", the blob is gone. That is no reason to tell the client the artifact does not exist. */
    @Test
    void handleProxyGet_cachedBlobMissing_fetchesAgain() {
        givenCachedJar(Instant.now(), new NotFoundResponse("Blob not found"));
        var fresh = new ContentResponse(new ByteArrayInputStream(new byte[1]), "application/java-archive", 1,
                Map.of(), Map.of());
        givenUpstreamAnswers(fresh);

        assertSame(fresh, handler.handleProxyGet(PROXY_REPO, JAR, request));
    }

    @Test
    void handleProxyGet_upstreamUnavailable_servesExpiredCopy() {
        givenCachedJar(Instant.now().minus(2, ChronoUnit.HOURS), CONTENT);
        givenUpstreamAnswers(new FormatResponse.ErrorResponseWithHeaders(
                503, "still being fetched", Map.of("Retry-After", "30"), null));

        assertInstanceOf(ContentResponse.class, handler.handleProxyGet(PROXY_REPO, JAR, request));
    }

    @Test
    void handleProxyGet_upstreamUnavailable_andExpiredCopyMissing_reportsTheUpstreamError() {
        givenCachedJar(Instant.now().minus(2, ChronoUnit.HOURS), new NotFoundResponse("Blob not found"));
        var upstreamError = new ErrorResponse(502, "upstream timeout");
        givenUpstreamAnswers(upstreamError);

        assertSame(upstreamError, handler.handleProxyGet(PROXY_REPO, JAR, request),
                "a 404 here would be remembered by the client");
    }

    @Test
    void mergeMetadata_onlyOneMemberHasIt_passesItOnAsItIs() throws Exception {
        byte[] metadata = "<metadata><something>MegaRepo does not know</something></metadata>".getBytes();
        InputStream member = spy(new ByteArrayInputStream(metadata));

        var merged = handler.mergeMetadata(HOSTED_REPO, "com/example/app/maven-metadata.xml", List.of(
                new NotFoundResponse("not here"),
                new ContentResponse(member, "application/xml", metadata.length, Map.of(), Map.of()))).orElseThrow();

        verify(member).close();
        assertArrayEquals(metadata, ((ContentResponse) merged).content().readAllBytes());
    }

    private void givenCachedJar(Instant lastModified, FormatResponse served) {
        AssetEntity asset = new AssetEntity();
        asset.setPath(JAR);
        asset.setBlobRef("default@cached");
        asset.setLastModified(lastModified);
        when(checksumFileHandler.isChecksumPath(JAR)).thenReturn(false);
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, JAR)).thenReturn(Optional.of(asset));
        when(assetStore.serve(asset)).thenReturn(served);
        ReflectionTestUtils.setField(handler, "proxyCacheChecker", new ProxyCacheChecker());
    }

    private void givenUpstreamAnswers(FormatResponse response) {
        ProxyFetchService proxyFetchService = mock(ProxyFetchService.class);
        when(proxyFetchService.fetchAndCache(eq(PROXY_REPO), eq(JAR), any())).thenReturn(Optional.of(response));
        ReflectionTestUtils.setField(handler, "proxyFetchService", proxyFetchService);
    }

    @Test
    void handleGroupGet_localCacheMiss_returnsNotFound() {
        when(checksumFileHandler.isChecksumPath("com/example/app/1.0/app-1.0.jar")).thenReturn(false);
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "com/example/app/1.0/app-1.0.jar"))
                .thenReturn(Optional.empty());

        RepositoryConfig groupRepo = new RepositoryConfig(
                REPO_ID, "maven-group", "maven2", RepositoryType.GROUP, true, BLOB_STORE_NAME, Map.of());

        var response = handler.handleGroupGet(groupRepo, "com/example/app/1.0/app-1.0.jar", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    private ServletInputStream createServletInputStream(byte[] data) {
        ByteArrayInputStream byteStream = new ByteArrayInputStream(data);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return byteStream.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                // no-op
            }

            @Override
            public int read() {
                return byteStream.read();
            }
        };
    }
}
