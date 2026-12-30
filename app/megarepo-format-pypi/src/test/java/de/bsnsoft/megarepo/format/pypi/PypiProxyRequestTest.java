package de.bsnsoft.megarepo.format.pypi;

import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.pypi.naming.PythonNameNormalizer;
import de.bsnsoft.megarepo.format.pypi.simple.PypiProxyUrlRewriter;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The proxy side of {@link PypiRequestHandler}: index pages, and the package files behind them. */
@ExtendWith(MockitoExtension.class)
class PypiProxyRequestTest {

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final RepositoryConfig PROXY = new RepositoryConfig(
            REPO_ID, "pypi-proxy", "pypi", RepositoryType.PROXY, true, "default",
            Map.of("proxy", Map.of("remoteUrl", "https://pypi.org")));

    private static final String WHEEL = "packages/numpy-2.0.0-py3-none-any.whl";
    private static final String WHEEL_URL =
            "https://files.pythonhosted.org/packages/ab/cd/numpy-2.0.0-py3-none-any.whl#sha256=1234";
    private static final String PAGE = "<a href=\"" + WHEEL_URL + "\">numpy</a>";

    @Mock private AssetJpaRepository assetRepository;
    @Mock private AssetStore assetStore;
    @Mock private ProxyFetchService proxyFetchService;

    private PypiRequestHandler handler;

    @BeforeEach
    void setUp() {
        handler = new PypiRequestHandler(assetRepository, assetStore, null, null, null,
                new PypiCoordinateExtractor(new PythonNameNormalizer()), new PypiProxyUrlRewriter());
        ReflectionTestUtils.setField(handler, "proxyFetchService", proxyFetchService);
        ReflectionTestUtils.setField(handler, "proxyCacheChecker", new ProxyCacheChecker());
    }

    @Test
    void indexPage_isRewrittenBeforeItIsCached_andTheFileLocationsAreRemembered() throws IOException {
        when(assetRepository.findByRepositoryIdAndPath(eq(REPO_ID), any())).thenReturn(Optional.empty());

        String cached = rewriteThroughHandler(PAGE);

        assertEquals("<a href=\"../../" + WHEEL + "#sha256=1234\">numpy</a>", cached);
        verify(assetStore).describe(PROXY, "proxy", Map.of(WHEEL, Map.of("upstreamUrl", WHEEL_URL)));
    }

    /** What the default repository {@code pypi-proxy} is configured with. It used to ask for /simple/simple/numpy. */
    @Test
    void remoteUrlThatNamesTheIndex_isUnderstood() {
        when(assetRepository.findByRepositoryIdAndPath(eq(REPO_ID), any())).thenReturn(Optional.empty());
        when(proxyFetchService.getRemoteUrl(PROXY)).thenReturn("https://pypi.org/simple");
        when(proxyFetchService.fetchFromUrl(any(), any(), any(), any(), any()))
                .thenReturn(new ErrorResponse(502, "not the point here"));

        handler.handleProxyGet(PROXY, "simple/numpy", null);

        verify(proxyFetchService).fetchFromUrl(
                eq(PROXY), eq("simple/numpy"), eq("https://pypi.org/simple/numpy"), any(), any());
    }

    @Test
    void packageFile_upstreamUnavailable_servesExpiredCopy() {
        AssetEntity wheel = wheel();
        wheel.setBlobRef("default@wheel");
        wheel.setSize(3L);
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, WHEEL)).thenReturn(Optional.of(wheel));
        when(proxyFetchService.fetchFromUrl(eq(PROXY), eq(WHEEL), eq(WHEEL_URL), any()))
                .thenReturn(new ErrorResponse(502, "upstream timeout"));
        when(assetStore.serve(wheel)).thenReturn(
                new ContentResponse(new ByteArrayInputStream(new byte[3]), "application/zip", 3, Map.of(), Map.of()));

        assertInstanceOf(ContentResponse.class, handler.handleProxyGet(PROXY, WHEEL, null));
    }

    /** pip asks for {@code numpy-2.0.0%2Bmkl}, and what the page of the index said is known by the name. */
    @Test
    void packageFile_isFoundWhicheverWayItsNameIsWritten() {
        assertEquals("packages/numpy-2.0.0+mkl.whl", handler.canonicalPath("packages/numpy-2.0.0%2Bmkl.whl"));
        assertEquals("packages/numpy-2.0.0+mkl.whl", handler.canonicalPath("packages/numpy-2.0.0+mkl.whl"));
    }

    @Test
    void indexPagesAreAnsweredByTheFirstMemberOfAGroup() {
        assertTrue(handler.isFirstHitMetadata("simple/numpy"));
    }

    /** Lets the handler ask for the page and runs the rewriter it passes along. */
    private String rewriteThroughHandler(String page) throws IOException {
        var options = ArgumentCaptor.forClass(ProxyFetchService.FetchOptions.class);
        when(proxyFetchService.getRemoteUrl(PROXY)).thenReturn("https://pypi.org");
        when(proxyFetchService.fetchFromUrl(
                        eq(PROXY), eq("simple/numpy"), eq("https://pypi.org/simple/numpy"), any(), options.capture()))
                .thenReturn(new ErrorResponse(502, "not the point here"));

        handler.handleProxyGet(PROXY, "simple/numpy", null);

        return new String(options.getValue().rewriter().rewrite(page.getBytes()).content());
    }

    private static AssetEntity wheel() {
        var asset = new AssetEntity();
        asset.setPath(WHEEL);
        asset.setLastModified(Instant.EPOCH);
        asset.setAttributes(Map.of("upstreamUrl", WHEEL_URL));
        return asset;
    }
}
