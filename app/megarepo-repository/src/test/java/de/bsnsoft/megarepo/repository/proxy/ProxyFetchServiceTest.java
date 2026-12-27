package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.format.ComponentCoordinateExtractor;
import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.ConnectException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProxyFetchServiceTest {

    @Mock
    private RemoteHttpClient remoteHttpClient;

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private ComponentJpaRepository componentRepository;

    @Mock
    private BlobStoreManager blobStoreManager;

    @Mock
    private NegativeCacheService negativeCacheService;

    @Mock
    private BlacklistService blacklistService;

    @Mock
    private AuditService auditService;

    private final InMemoryBlobStore blobStore = new InMemoryBlobStore();

    @Mock
    private ComponentCoordinateExtractor extractor;

    private final AtomicLong clock = new AtomicLong();

    private final UpstreamAvailability availability =
            new UpstreamAvailability(Duration.ofSeconds(30), new SimpleMeterRegistry(), clock::get);

    private ProxyFetchService service;

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final String REMOTE_URL = "https://repo.maven.apache.org/maven2";

    /**
     * The ProxyFetchService method a request ends up in once it has coalesced onto an in-flight
     * fetch. Used by {@link #awaitCoalescing(Thread, Duration)} to observe that a concurrent
     * request really is waiting rather than fetching. Rename it there, rename it here.
     */
    private static final String COALESCING_METHOD = "awaitOutcome";

    @BeforeEach
    void setUp() {
        service = new ProxyFetchService(
                remoteHttpClient,
                availability,
                assetRepository,
                componentRepository,
                blobStoreManager,
                negativeCacheService,
                blacklistService,
                auditService,
                Duration.ofSeconds(30));
    }

    @Test
    void successfulFetch_cachesAssetAndReturnsContent() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";
        byte[] content = "jar-content".getBytes();

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                200, new ByteArrayInputStream(content), content.length, "application/java-archive");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        when(blobStoreManager.get("default")).thenReturn(blobStore);

        var coords = new ComponentCoordinates("com.example", "artifact", "1.0", Map.of());
        when(extractor.extractFromPath(path)).thenReturn(Optional.of(coords));

        var component = createComponent();
        when(componentRepository.findOrCreate(REPO_ID, "maven2", "com.example", "artifact", "1.0"))
                .thenReturn(component);

        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, path)).thenReturn(Optional.empty());
        when(assetRepository.save(any(AssetEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ContentResponse.class, result.get());

        ContentResponse contentResponse = (ContentResponse) result.get();
        assertEquals("application/java-archive", contentResponse.contentType());
        assertEquals(content.length, contentResponse.contentLength());

        verify(assetRepository).save(any(AssetEntity.class));
    }

    @Test
    void remote404_storesNegativeCache_returnsNotFound() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/missing/1.0/missing-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);
        when(negativeCacheService.getNegativeCacheTtl(repo)).thenReturn(1440);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                404, InputStream.nullInputStream(), 0, "text/html");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(NotFoundResponse.class, result.get());
        verify(negativeCacheService).cacheNegativeResult(REPO_ID, path, 1440);
    }

    @Test
    void remoteServerError_returnsErrorResponse() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/broken/1.0/broken-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                500, InputStream.nullInputStream(), 0, "text/html");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ErrorResponse.class, result.get());
        ErrorResponse error = (ErrorResponse) result.get();
        assertEquals(502, error.statusCode());
    }

    @Test
    void negativelyCached_skipsRemoteFetch() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/cached-negative/1.0/artifact-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(true);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isEmpty());
        verify(remoteHttpClient, never()).fetch(anyString(), any());
    }

    @Test
    void negativeCacheDisabled_doesNotCheckCache() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";
        byte[] content = "data".getBytes();

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                200, new ByteArrayInputStream(content), content.length, "application/octet-stream");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        when(blobStoreManager.get("default")).thenReturn(blobStore);

        when(extractor.extractFromPath(path)).thenReturn(Optional.empty());
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, path)).thenReturn(Optional.empty());
        when(assetRepository.save(any(AssetEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        verify(negativeCacheService, never()).isNegativelyCached(any(), anyString());
    }

    @Test
    void upstreamTimeout_returnsErrorWith502() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);

        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any()))
                .thenThrow(new UpstreamTimeoutException("Upstream timeout after 2 attempt(s)", null));

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ErrorResponse.class, result.get());
        ErrorResponse error = (ErrorResponse) result.get();
        assertEquals(502, error.statusCode());
        assertTrue(error.message().contains("timeout"));
    }

    @Test
    void upstream5xx_returns502WithClearMessage() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                503, InputStream.nullInputStream(), 0, "text/html");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ErrorResponse.class, result.get());
        ErrorResponse error = (ErrorResponse) result.get();
        assertEquals(502, error.statusCode());
        assertTrue(error.message().contains("Upstream server error"));
        assertTrue(error.message().contains("503"));
    }

    @Test
    void ioException_returnsErrorResponse() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);

        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any()))
                .thenThrow(new IOException("Connection refused"));

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ErrorResponse.class, result.get());
        ErrorResponse error = (ErrorResponse) result.get();
        assertEquals(502, error.statusCode());
        assertTrue(error.message().contains("Connection refused"));
    }

    @Test
    void nonOkStatusWithNullBody_returns502_doesNotThrowNpe() throws IOException {
        // Reproduces the eurodata report: a forward proxy returns a non-2xx status
        // (e.g. 403/407) with a null response body. The error-handling branch must not
        // call body().close() on null and crash with a 500 NPE.
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(403, null, 0, "text/html");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ErrorResponse.class, result.get());
        assertEquals(502, ((ErrorResponse) result.get()).statusCode());
    }

    @Test
    void status404WithNullBody_returnsNotFound_doesNotThrowNpe() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/missing/1.0/missing-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.isNegativelyCached(REPO_ID, path)).thenReturn(false);
        when(negativeCacheService.getNegativeCacheTtl(repo)).thenReturn(1440);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(404, null, 0, "text/html");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(NotFoundResponse.class, result.get());
        verify(negativeCacheService).cacheNegativeResult(REPO_ID, path, 1440);
    }

    @Test
    void status200WithNullBody_returns502_doesNotThrowNpe() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(200, null, -1, "application/octet-stream");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ErrorResponse.class, result.get());
        assertEquals(502, ((ErrorResponse) result.get()).statusCode());
        // Must not have attempted to store an empty blob
        verify(assetRepository, never()).save(any(AssetEntity.class));
    }

    @Test
    void getRemoteUrl_dropsCredentialsFromTheUrl() {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "maven-proxy", "maven2", RepositoryType.PROXY, true, "default",
                Map.of("proxy", Map.of("remoteUrl", "https://bob:s3cret@repo.example.com/maven2/")));

        assertEquals("https://repo.example.com/maven2", service.getRemoteUrl(repo));
    }

    @Test
    void getRemoteUrl_stripsTrailingSlash() {
        RepositoryConfig repo = new RepositoryConfig(
                REPO_ID,
                "proxy-repo",
                "maven2",
                RepositoryType.PROXY,
                true,
                "default",
                Map.of("proxy", Map.of("remoteUrl", "https://repo.example.com/maven2/")));

        String url = service.getRemoteUrl(repo);
        assertEquals("https://repo.example.com/maven2", url);
    }

    @Test
    void remote404_negativeCacheDisabled_doesNotStoreEntry() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/missing/1.0/missing-1.0.jar";

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                404, InputStream.nullInputStream(), 0, "text/html");
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(remoteResponse);

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(NotFoundResponse.class, result.get());
        verify(negativeCacheService, never()).cacheNegativeResult(any(), anyString(), anyInt());
    }

    @Test
    void concurrentRequests_sameArtifact_fetchesFromRemoteOnlyOnce() throws Exception {
        RepositoryConfig repo = createProxyRepo();
        String path = "com/example/artifact/1.0/artifact-1.0.jar";
        byte[] content = "jar-content".getBytes();

        AtomicInteger remoteFetchCount = new AtomicInteger(0);
        CountDownLatch fetchStarted = new CountDownLatch(1);
        CountDownLatch proceedWithFetch = new CountDownLatch(1);

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenAnswer(invocation -> {
            remoteFetchCount.incrementAndGet();
            // Signal that we've entered the fetch, then block so the second thread
            // arrives at putIfAbsent while this fetch is still in progress
            fetchStarted.countDown();
            if (!proceedWithFetch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Fetch gate was never released");
            }
            return new RemoteHttpClient.RemoteResponse(
                    200, new ByteArrayInputStream(content), content.length, "application/java-archive");
        });

        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(extractor.extractFromPath(path)).thenReturn(Optional.empty());
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, path)).thenReturn(Optional.empty());
        when(assetRepository.save(any(AssetEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        AtomicReference<Thread> secondThread = new AtomicReference<>();
        CountDownLatch secondThreadRunning = new CountDownLatch(1);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            // Submit first request - it will enter the fetch and block on proceedWithFetch
            Future<Optional<FormatResponse>> future1 =
                    executor.submit(() -> service.fetchAndCache(repo, path, extractor));

            // Wait until the first request has started the remote fetch (future is in the map)
            assertTrue(fetchStarted.await(10, TimeUnit.SECONDS), "First thread should start fetching");

            // Submit second request - it will find the existing future via putIfAbsent
            Future<Optional<FormatResponse>> future2 = executor.submit(() -> {
                secondThread.set(Thread.currentThread());
                secondThreadRunning.countDown();
                return service.fetchAndCache(repo, path, extractor);
            });

            // Do NOT release the gate just because the second request has been *submitted*: the
            // pool may not have scheduled it yet, and the first request would then finish and drop
            // its in-flight entry before the second one ever gets to coalesce - the second request
            // would legitimately fetch again and the count would be 2 (the CI flake). Wait until
            // the second request is provably inside the single-flight wait instead.
            assertTrue(secondThreadRunning.await(10, TimeUnit.SECONDS), "Second thread should start");
            awaitCoalescing(secondThread.get(), Duration.ofSeconds(10));
            assertEquals(1, remoteFetchCount.get(), "Only the first thread may reach the remote");

            // Release the fetch so both futures complete
            proceedWithFetch.countDown();

            Optional<FormatResponse> result1 = future1.get(10, TimeUnit.SECONDS);
            Optional<FormatResponse> result2 = future2.get(10, TimeUnit.SECONDS);

            assertTrue(result1.isPresent());
            assertTrue(result2.isPresent());
            assertEquals(1, remoteFetchCount.get(), "Remote should be fetched exactly once for concurrent requests");
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Blocks until {@code thread} has entered {@code ProxyFetchService.awaitOutcome},
     * i.e. until it has passed {@code putIfAbsent}, found the in-flight future of the first
     * request and started waiting on it. That frame is only reachable from the coalescing branch,
     * so its presence proves the two requests really do overlap - which is what the "fetched
     * exactly once" assertion is about. Without this gate the test depends on thread scheduling.
     */
    private static void awaitCoalescing(Thread thread, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (thread.getState() == Thread.State.TERMINATED) {
                throw new IllegalStateException("Second request finished before it could coalesce");
            }
            if (isCoalescing(thread)) {
                return;
            }
            Thread.sleep(1);
        }
        throw new IllegalStateException(
                "Second request never reached ProxyFetchService." + COALESCING_METHOD
                        + " (thread state: " + thread.getState() + ")");
    }

    @Test
    void storedContentIsServedWithTheChecksumsOfWhatWasStored() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "lib.jar", new ByteArrayInputStream("jar-content".getBytes()), -1);

        var response = (ContentResponse) service.fetchAndCache(repo, "lib.jar", null).orElseThrow();

        assertEquals("jar-content", new String(response.content().readAllBytes()));
        assertEquals(11, response.contentLength());
        assertEquals(sha1("jar-content"), response.checksums().get("sha1"));

        var saved = ArgumentCaptor.forClass(AssetEntity.class);
        verify(assetRepository).save(saved.capture());
        assertEquals(response.checksums().get("sha256"), saved.getValue().getChecksumSha256());
        assertEquals(11L, saved.getValue().getSize());
    }

    @Test
    void transferThatBreaksOff_isAnUpstreamError_andNothingIsStored() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "lib.jar", brokenAfter(100_000), 1_000_000);

        FormatResponse response = service.fetchAndCache(repo, "lib.jar", null).orElseThrow();

        assertInstanceOf(ErrorResponse.class, response);
        assertEquals(502, ((ErrorResponse) response).statusCode());
        assertEquals(0, blobStore.count(), "half an artifact must not become a blob");
        verify(assetRepository, never()).save(any(AssetEntity.class));
    }

    @Test
    void stalledTransfer_isReportedAsTimeout() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "lib.jar", new InputStream() {
            @Override
            public int read() throws IOException {
                throw new UpstreamTimeoutException("Upstream sent nothing for 30000 ms", null);
            }
        }, 1_000);

        var response = (ErrorResponse) service.fetchAndCache(repo, "lib.jar", null).orElseThrow();

        assertEquals(502, response.statusCode());
        assertTrue(response.message().contains("timeout"), response.message());
        assertEquals(0, blobStore.count());
    }

    @Test
    void assetThatCannotBeRecorded_leavesNoBlobBehind() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "lib.jar", new ByteArrayInputStream("jar-content".getBytes()), 11);
        when(assetRepository.save(any(AssetEntity.class))).thenThrow(new IllegalStateException("database is gone"));

        assertThrows(IllegalStateException.class, () -> service.fetchAndCache(repo, "lib.jar", null));

        assertEquals(0, blobStore.count());
    }

    @Test
    void assetRowInsertedByAnotherRequest_isUpdatedInstead() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "lib.jar", new ByteArrayInputStream("jar-content".getBytes()), 11);
        var existing = new AssetEntity();
        existing.setId(UUID.randomUUID());
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "lib.jar"))
                .thenReturn(Optional.empty(), Optional.of(existing));
        when(assetRepository.save(any(AssetEntity.class)))
                .thenThrow(new DataIntegrityViolationException("assets_repository_id_path_key"))
                .thenAnswer(inv -> inv.getArgument(0));

        assertInstanceOf(ContentResponse.class, service.fetchAndCache(repo, "lib.jar", null).orElseThrow());

        verify(assetRepository).save(existing);
        assertNotNull(existing.getBlobRef());
    }

    /**
     * 3 GB cannot be held in a byte array, whatever the heap: the old code failed here
     * with an OutOfMemoryError. The store below only counts, so this takes a moment.
     */
    @Test
    void artifactLargerThanAnyByteArray_isStreamed() throws IOException {
        long size = 3L * 1024 * 1024 * 1024;
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "huge.bin", new ZeroStream(size), size);
        var ref = new BlobRef("default", "huge");
        BlobStore counting = mock(BlobStore.class);
        when(blobStoreManager.get("default")).thenReturn(counting);
        when(counting.store(any(InputStream.class), eq(size), any())).thenAnswer(inv -> {
            long stored = inv.getArgument(0, InputStream.class).transferTo(OutputStream.nullOutputStream());
            assertEquals(size, stored);
            return ref;
        });
        when(counting.get(ref)).thenReturn(Optional.of(new Blob(ref, InputStream.nullInputStream(),
                new BlobProperties(size, "application/octet-stream", Map.of(), Instant.now(), Map.of()))));

        var response = (ContentResponse) service.fetchAndCache(repo, "huge.bin", null).orElseThrow();

        assertEquals(size, response.contentLength());
    }

    @Test
    void waitingRequests_eachReadTheirOwnCopyOfTheStoredBlob() throws Exception {
        RepositoryConfig repo = createProxyRepo();
        byte[] content = "jar-content".repeat(10_000).getBytes();
        var gate = new CountDownLatch(1);
        givenUpstream(repo, "lib.jar", gated(gate, content), content.length);

        ExecutorService executor = Executors.newFixedThreadPool(20);
        try {
            List<Future<byte[]>> results = new ArrayList<>();
            List<Thread> threads = new CopyOnWriteArrayList<>();
            for (int i = 0; i < 20; i++) {
                results.add(executor.submit(() -> {
                    threads.add(Thread.currentThread());
                    var response = (ContentResponse) service.fetchAndCache(repo, "lib.jar", null).orElseThrow();
                    return response.content().readAllBytes();
                }));
            }
            awaitCoalescingOfAllBut(1, threads, 20);
            gate.countDown();

            for (Future<byte[]> result : results) {
                assertArrayEquals(content, result.get(10, TimeUnit.SECONDS));
            }
        } finally {
            executor.shutdownNow();
        }
        verify(remoteHttpClient, times(1)).fetch(anyString(), any());
        assertEquals(1, blobStore.count());
    }

    @Test
    void waitingTooLong_asksTheClientToComeBack_insteadOfClaimingNotFound() throws Exception {
        service = new ProxyFetchService(remoteHttpClient, availability, assetRepository, componentRepository,
                blobStoreManager, negativeCacheService, blacklistService, auditService, Duration.ofMillis(50));
        RepositoryConfig repo = createProxyRepo();
        var gate = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        when(negativeCacheService.isEnabled(repo)).thenReturn(false);
        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(remoteHttpClient.fetch(anyString(), any())).thenAnswer(inv -> {
            started.countDown();
            return new RemoteHttpClient.RemoteResponse(200, gated(gate, new byte[10]), 10, "application/zip");
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<FormatResponse>> fetching =
                    executor.submit(() -> service.fetchAndCache(repo, "lib.jar", null));
            assertTrue(started.await(10, TimeUnit.SECONDS));

            FormatResponse waited = service.fetchAndCache(repo, "lib.jar", null).orElseThrow();

            assertInstanceOf(ErrorResponseWithHeaders.class, waited);
            assertEquals(503, ((ErrorResponseWithHeaders) waited).statusCode());
            assertEquals("30", ((ErrorResponseWithHeaders) waited).headers().get("Retry-After"));
            assertTrue(waited.isServerError(), "handlers fall back to a stale copy, groups go on searching");

            // The same through the other entry point
            assertTrue(service.fetchFromUrl(repo, "lib.jar", "https://cdn.example.com/lib.jar", null).isServerError());

            gate.countDown();
            assertInstanceOf(ContentResponse.class, fetching.get(10, TimeUnit.SECONDS).orElseThrow());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void rewriter_runsOnce_andItsResultIsWhatIsCached() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "simple/numpy", new ByteArrayInputStream("upstream".getBytes()), 8);
        var runs = new AtomicInteger();

        var response = (ContentResponse) service.fetchAndCache(repo, "simple/numpy", null,
                ProxyFetchService.FetchOptions.rewriting(document -> {
                    runs.incrementAndGet();
                    return new ProxyFetchService.RewrittenDocument(
                            (new String(document) + " rewritten").getBytes(), "text/html;charset=utf-8");
                })).orElseThrow();

        assertEquals("upstream rewritten", new String(response.content().readAllBytes()));
        assertEquals("text/html;charset=utf-8", response.contentType());
        assertEquals(1, runs.get());
        assertEquals(1, blobStore.count());
    }

    @Test
    void failingRewriter_cachesTheUpstreamDocumentUnchanged() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "simple/numpy", new ByteArrayInputStream("upstream".getBytes()), 8);

        var response = (ContentResponse) service.fetchAndCache(repo, "simple/numpy", null,
                ProxyFetchService.FetchOptions.rewriting(document -> {
                    throw new IllegalStateException("cannot store the mapping");
                })).orElseThrow();

        assertEquals("upstream", new String(response.content().readAllBytes()));
    }

    @Test
    void failingNegativeCache_doesNotTurnANotFoundIntoAnError() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        when(negativeCacheService.isEnabled(repo)).thenReturn(true);
        when(negativeCacheService.getNegativeCacheTtl(repo)).thenReturn(60);
        doThrow(new DataIntegrityViolationException("negative_cache_pkey"))
                .when(negativeCacheService).cacheNegativeResult(REPO_ID, "missing.jar", 60);
        when(remoteHttpClient.fetch(anyString(), any()))
                .thenReturn(new RemoteHttpClient.RemoteResponse(404, InputStream.nullInputStream(), 0, "text/html"));

        assertInstanceOf(NotFoundResponse.class, service.fetchAndCache(repo, "missing.jar", null).orElseThrow());
    }

    @Test
    void unreachableUpstream_isAskedOnce_andTheOthersAreToldWhy() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        when(negativeCacheService.isEnabled(repo)).thenReturn(false);
        when(remoteHttpClient.fetch(anyString(), any())).thenThrow(new ConnectException("Connection refused"));

        assertTrue(service.fetchAndCache(repo, "first.jar", null).orElseThrow().isServerError());
        var skipped = (ErrorResponseWithHeaders) service.fetchAndCache(repo, "second.jar", null).orElseThrow();

        assertEquals(502, skipped.statusCode());
        assertEquals("The upstream of proxy repository '%s' is unavailable: the connection failed. Next try in 30 s."
                .formatted(repo.name()), skipped.message());
        verify(remoteHttpClient, times(1)).fetch(anyString(), any());
    }

    @Test
    void downloadThatFallsSilent_countsAsUnreachable() throws IOException {
        RepositoryConfig repo = createProxyRepo();
        givenUpstream(repo, "lib.jar", new FilterInputStream(InputStream.nullInputStream()) {
            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                throw new UpstreamTimeoutException("Upstream sent nothing", null);
            }
        }, 1000);

        assertTrue(service.fetchAndCache(repo, "lib.jar", null).orElseThrow().isServerError());

        assertEquals(Optional.of("it stopped sending in the middle of a download"),
                availability.outageOf(repo.name()));
    }

    @Test
    void hurriedRequest_doesNotWaitForARunningFetchThatGotNoAnswerYet() throws Exception {
        RepositoryConfig repo = createProxyRepo();
        var upstreamAnswers = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        when(negativeCacheService.isEnabled(repo)).thenReturn(false);
        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(remoteHttpClient.fetch(anyString(), any())).thenAnswer(inv -> {
            started.countDown();
            assertTrue(upstreamAnswers.await(10, TimeUnit.SECONDS));
            return new RemoteHttpClient.RemoteResponse(200, new ByteArrayInputStream(new byte[10]), 10, "text/plain");
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<FormatResponse>> patient =
                    executor.submit(() -> service.fetchAndCache(repo, "lib.jar", null));
            assertTrue(started.await(10, TimeUnit.SECONDS));

            var hurried = UpstreamPatience.limitedTo(
                    Duration.ofMillis(50), () -> service.fetchAndCache(repo, "lib.jar", null).orElseThrow());

            assertTrue(hurried.ranOut());
            assertTrue(hurried.result().isServerError());

            upstreamAnswers.countDown();
            assertInstanceOf(ContentResponse.class, patient.get(10, TimeUnit.SECONDS).orElseThrow());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void hurriedRequest_waitsForADownloadThatIsUnderWay() throws Exception {
        RepositoryConfig repo = createProxyRepo();
        byte[] content = "jar-content".getBytes();
        var gate = new CountDownLatch(1);
        givenUpstream(repo, "lib.jar", gated(gate, content), content.length);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> service.fetchAndCache(repo, "lib.jar", null));
            verify(blobStoreManager, timeout(10_000)).get("default");
            Future<UpstreamPatience.Attempt<FormatResponse>> hurried = executor.submit(() -> UpstreamPatience.limitedTo(
                    Duration.ofMillis(50), () -> service.fetchAndCache(repo, "lib.jar", null).orElseThrow()));
            Thread.sleep(300);
            assertFalse(hurried.isDone(), "the upstream is answering, so patience does not run out");
            gate.countDown();

            assertInstanceOf(ContentResponse.class, hurried.get(10, TimeUnit.SECONDS).result());
            assertFalse(hurried.get().ranOut());
            first.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    /** The first request was in a hurry and gave up. The one that waited for it is not, and asks itself. */
    @Test
    void patientRequest_doesNotInheritThatAHurriedOneGaveUp() throws Exception {
        RepositoryConfig repo = createProxyRepo();
        var bothAreHere = new CountDownLatch(1);
        when(negativeCacheService.isEnabled(repo)).thenReturn(false);
        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(remoteHttpClient.fetch(anyString(), any()))
                .thenAnswer(inv -> {
                    assertTrue(bothAreHere.await(10, TimeUnit.SECONDS));
                    throw new UpstreamTooSlowException("No answer", null);
                })
                .thenAnswer(inv -> new RemoteHttpClient.RemoteResponse(
                        200, new ByteArrayInputStream(new byte[10]), 10, "text/plain"));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Thread> threads = new CopyOnWriteArrayList<>();
            Future<UpstreamPatience.Attempt<FormatResponse>> hurried = executor.submit(() -> {
                threads.add(Thread.currentThread());
                return UpstreamPatience.limitedTo(
                        Duration.ofSeconds(5), () -> service.fetchAndCache(repo, "lib.jar", null).orElseThrow());
            });
            verify(remoteHttpClient, timeout(10_000)).fetch(anyString(), any());
            Future<Optional<FormatResponse>> patient = executor.submit(() -> {
                threads.add(Thread.currentThread());
                return service.fetchAndCache(repo, "lib.jar", null);
            });
            awaitCoalescingOfAllBut(1, threads, 2);
            bothAreHere.countDown();

            assertTrue(hurried.get(10, TimeUnit.SECONDS).ranOut());
            assertInstanceOf(ContentResponse.class, patient.get(10, TimeUnit.SECONDS).orElseThrow());
        } finally {
            executor.shutdownNow();
        }
    }

    private void givenUpstream(RepositoryConfig repo, String path, InputStream body, long contentLength)
            throws IOException {
        lenient().when(negativeCacheService.isEnabled(repo)).thenReturn(false);
        lenient().when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(remoteHttpClient.fetch(eq(REMOTE_URL + "/" + path), any())).thenReturn(
                new RemoteHttpClient.RemoteResponse(200, body, contentLength, "application/octet-stream"));
    }

    private static String sha1(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(content.getBytes()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static InputStream brokenAfter(int bytes) {
        return new SequenceInputStream(new ByteArrayInputStream(new byte[bytes]), new InputStream() {
            @Override
            public int read() throws IOException {
                throw new EOFException("fixed content-length: 1000000, bytes received: " + bytes);
            }
        });
    }

    /** Delivers {@code content} once the gate opens. */
    private static InputStream gated(CountDownLatch gate, byte[] content) {
        return new FilterInputStream(new ByteArrayInputStream(content)) {
            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                try {
                    if (!gate.await(30, TimeUnit.SECONDS)) {
                        throw new IOException("Gate was never opened");
                    }
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return super.read(buffer, offset, length);
            }
        };
    }

    private static void awaitCoalescingOfAllBut(int fetching, List<Thread> threads, int total) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (threads.stream().filter(ProxyFetchServiceTest::isCoalescing).count() < total - fetching) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Not all requests are waiting");
            }
            Thread.sleep(1);
        }
    }

    private static boolean isCoalescing(Thread thread) {
        for (StackTraceElement frame : thread.getStackTrace()) {
            if (ProxyFetchService.class.getName().equals(frame.getClassName())
                    && COALESCING_METHOD.equals(frame.getMethodName())) {
                return true;
            }
        }
        return false;
    }

    /** {@code size} zero bytes, without holding any of them. */
    private static final class ZeroStream extends InputStream {
        private long remaining;

        ZeroStream(long size) {
            this.remaining = size;
        }

        @Override
        public int read() {
            return remaining-- > 0 ? 0 : -1;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (remaining <= 0) {
                return -1;
            }
            int count = (int) Math.min(length, remaining);
            remaining -= count;
            return count;
        }
    }

    @Test
    void flatAuthCredentials_usedForUpstreamAuth() throws IOException {
        RepositoryConfig repo = new RepositoryConfig(
                REPO_ID,
                "proxy-repo",
                "maven2",
                RepositoryType.PROXY,
                true,
                "default",
                Map.of("proxy", Map.of(
                        "remoteUrl", REMOTE_URL,
                        "username", "myuser",
                        "password", "mypass")));

        String path = "com/example/artifact/1.0/artifact-1.0.jar";
        byte[] content = "data".getBytes();

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                200, new ByteArrayInputStream(content), content.length, "application/octet-stream");
        when(remoteHttpClient.fetchWithAuth(
                        eq(REMOTE_URL + "/" + path), eq("myuser"), eq("mypass"), any()))
                .thenReturn(remoteResponse);

        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(extractor.extractFromPath(path)).thenReturn(Optional.empty());
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, path)).thenReturn(Optional.empty());
        when(assetRepository.save(any(AssetEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ContentResponse.class, result.get());
        // Verify that fetchWithAuth was called (not plain fetch)
        verify(remoteHttpClient).fetchWithAuth(anyString(), eq("myuser"), eq("mypass"), any());
        verify(remoteHttpClient, never()).fetch(anyString(), any());
    }

    @Test
    void nestedAuthCredentials_stillWork() throws IOException {
        RepositoryConfig repo = new RepositoryConfig(
                REPO_ID,
                "proxy-repo",
                "maven2",
                RepositoryType.PROXY,
                true,
                "default",
                Map.of("proxy", Map.of(
                        "remoteUrl", REMOTE_URL,
                        "authentication", Map.of("username", "nesteduser", "password", "nestedpass"))));

        String path = "com/example/artifact/1.0/artifact-1.0.jar";
        byte[] content = "data".getBytes();

        when(negativeCacheService.isEnabled(repo)).thenReturn(false);

        var remoteResponse = new RemoteHttpClient.RemoteResponse(
                200, new ByteArrayInputStream(content), content.length, "application/octet-stream");
        when(remoteHttpClient.fetchWithAuth(
                        eq(REMOTE_URL + "/" + path), eq("nesteduser"), eq("nestedpass"), any()))
                .thenReturn(remoteResponse);

        when(blobStoreManager.get("default")).thenReturn(blobStore);
        when(extractor.extractFromPath(path)).thenReturn(Optional.empty());
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, path)).thenReturn(Optional.empty());
        when(assetRepository.save(any(AssetEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        Optional<FormatResponse> result = service.fetchAndCache(repo, path, extractor);

        assertTrue(result.isPresent());
        assertInstanceOf(ContentResponse.class, result.get());
        verify(remoteHttpClient).fetchWithAuth(anyString(), eq("nesteduser"), eq("nestedpass"), any());
    }

    /** A private PyPI index can link to files.pythonhosted.org, which is not to know its password. */
    @Test
    void fileOnAnotherServer_isFetchedWithoutTheLogin() throws IOException {
        RepositoryConfig repo = new RepositoryConfig(
                REPO_ID, "pypi-private", "pypi", RepositoryType.PROXY, true, "default",
                Map.of("proxy", Map.of(
                        "remoteUrl", "https://pypi.example.com/simple/", "username", "myuser", "password", "mypass")));
        lenient().when(remoteHttpClient.fetch(anyString(), any())).thenReturn(
                new RemoteHttpClient.RemoteResponse(404, InputStream.nullInputStream(), 0, "text/html"));

        service.fetchFromUrl(repo, "packages/a.whl", "https://files.pythonhosted.org/packages/a.whl", null);

        verify(remoteHttpClient).fetch(eq("https://files.pythonhosted.org/packages/a.whl"), any());
        verify(remoteHttpClient, never()).fetchWithAuth(anyString(), anyString(), anyString(), any());
    }

    private RepositoryConfig createProxyRepo() {
        return new RepositoryConfig(
                REPO_ID,
                "proxy-repo",
                "maven2",
                RepositoryType.PROXY,
                true,
                "default",
                Map.of("proxy", Map.of("remoteUrl", REMOTE_URL)));
    }

    private ComponentEntity createComponent() {
        var component = new ComponentEntity();
        component.setId(UUID.randomUUID());
        component.setRepositoryId(REPO_ID);
        component.setFormat("maven2");
        component.setNamespace("com.example");
        component.setName("artifact");
        component.setVersion("1.0");
        component.setCreatedAt(Instant.now());
        component.setUpdatedAt(Instant.now());
        return component;
    }
}
