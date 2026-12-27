package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.format.ComponentCoordinateExtractor;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.security.SecretAttributes;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Fetches artifacts from the upstream of a proxy repository and caches them.
 *
 * <p>The body is streamed from the upstream straight into the blob store, which
 * computes the checksums on the way and makes the blob visible only once it is
 * complete. The client is then served from the stored blob. Artifacts are never
 * held in memory, so their size is limited by the blob store and not by the heap.
 *
 * <p>What comes back distinguishes three cases, and a group relies on it:
 * the content, "the upstream does not have it" ({@link FormatResponse#isNotFound()}),
 * and "the upstream could not be asked" ({@link FormatResponse#isServerError()}).
 */
@Service
public class ProxyFetchService {

    private static final Logger log = LoggerFactory.getLogger(ProxyFetchService.class);

    /** What a waiting client is told to pause before it asks again. */
    private static final String RETRY_AFTER_SECONDS = "30";

    private final RemoteHttpClient remoteHttpClient;
    private final UpstreamAvailability upstreamAvailability;
    private final AssetJpaRepository assetRepository;
    private final ComponentJpaRepository componentRepository;
    private final BlobStoreManager blobStoreManager;
    private final NegativeCacheService negativeCacheService;
    private final BlacklistService blacklistService;
    private final AuditService auditService;
    private final Duration coalescedWaitTimeout;

    /**
     * Fetches currently in progress. When several requests want the same artifact,
     * the first one fetches it and the others wait for its {@link Outcome}. That
     * outcome names the stored blob but carries no content: each waiting request
     * opens the blob itself, so they neither share a stream nor hold a copy.
     */
    private final ConcurrentHashMap<String, Running> inFlightRequests = new ConcurrentHashMap<>();

    public ProxyFetchService(
            RemoteHttpClient remoteHttpClient,
            UpstreamAvailability upstreamAvailability,
            AssetJpaRepository assetRepository,
            ComponentJpaRepository componentRepository,
            BlobStoreManager blobStoreManager,
            NegativeCacheService negativeCacheService,
            BlacklistService blacklistService,
            AuditService auditService,
            @Value("${megarepo.proxy.coalesced-wait-timeout:5m}") Duration coalescedWaitTimeout) {
        this.remoteHttpClient = remoteHttpClient;
        this.upstreamAvailability = upstreamAvailability;
        this.assetRepository = assetRepository;
        this.componentRepository = componentRepository;
        this.blobStoreManager = blobStoreManager;
        this.negativeCacheService = negativeCacheService;
        this.blacklistService = blacklistService;
        this.auditService = auditService;
        this.coalescedWaitTimeout = coalescedWaitTimeout;
    }

    /**
     * Rewrites a document once, before it is cached. Meant for metadata whose links
     * have to point at MegaRepo: the whole body is held in memory, so this is not
     * for artifacts.
     *
     * <p>Runs in the one request that fetches, never in those waiting for it. If it
     * throws, the upstream document is cached and served unchanged.
     */
    @FunctionalInterface
    public interface DocumentRewriter {
        RewrittenDocument rewrite(byte[] upstreamDocument) throws IOException;
    }

    public record RewrittenDocument(byte[] content, String contentType) {}

    /**
     * Per-request tuning for an upstream fetch.
     *
     * @param requestHeaders extra headers to send upstream. Formats use this to negotiate a
     *                       cheaper representation — npm, for example, forwards the client's
     *                       {@code Accept: application/vnd.npm.install-v1+json} so the registry
     *                       returns the abbreviated packument instead of the full document.
     * @param cachePath      the asset path the result is cached under. Defaults to the request
     *                       path; formats override it when the same upstream path can yield
     *                       different representations that must not overwrite each other.
     * @param rewriter       applied to the document before it is cached; {@code null} caches the
     *                       upstream bytes as they are.
     */
    public record FetchOptions(Map<String, String> requestHeaders, String cachePath, DocumentRewriter rewriter) {

        private static final FetchOptions DEFAULTS = new FetchOptions(Map.of(), null);

        public static FetchOptions defaults() {
            return DEFAULTS;
        }

        public static FetchOptions rewriting(DocumentRewriter rewriter) {
            return new FetchOptions(Map.of(), null, rewriter);
        }

        public FetchOptions(Map<String, String> requestHeaders, String cachePath) {
            this(requestHeaders, cachePath, null);
        }

        public FetchOptions {
            requestHeaders = requestHeaders == null ? Map.of() : Map.copyOf(requestHeaders);
        }

        String cachePathOr(String requestPath) {
            return cachePath == null || cachePath.isBlank() ? requestPath : cachePath;
        }
    }

    /** One artifact to fetch: where it comes from and where it is cached. */
    private record Fetch(
            RepositoryConfig repo,
            String path,
            String url,
            String cachePath,
            FetchOptions options,
            ComponentCoordinateExtractor extractor) {

        String key() {
            return repo.id() + ":" + cachePath;
        }
    }

    /** How a fetch ended, in a form that any number of waiting requests can use. */
    private sealed interface Outcome {

        /** The artifact is in the blob store. */
        record Stored(BlobRef blobRef, String contentType, BlobProperties properties) implements Outcome {}

        /** There is no artifact, and this is what to answer: a 404, a block, an upstream error. */
        record Refused(FormatResponse response) implements Outcome {}

        /** The negative cache says the upstream does not have it. */
        record KnownMissing() implements Outcome {}

        /** The fetching request was in a hurry and stopped waiting. Others may have more time. */
        record GaveUp(FormatResponse response) implements Outcome {}
    }

    /**
     * A fetch in progress.
     *
     * @param answered completes when the upstream starts to answer
     */
    private record Running(CompletableFuture<Void> answered, CompletableFuture<Outcome> outcome) {

        Running() {
            this(new CompletableFuture<>(), new CompletableFuture<>());
        }
    }

    /** An outcome together with the blob the fetching request already has open, if there is one. */
    private record Fetched(Outcome outcome, Blob blob) {

        static Fetched refused(FormatResponse response) {
            return new Fetched(new Outcome.Refused(response), null);
        }
    }

    /**
     * Fetches the path from the repository's upstream and caches it.
     *
     * @return the response, or empty if the negative cache already knows that the
     *     upstream does not have it
     */
    public Optional<FormatResponse> fetchAndCache(
            RepositoryConfig repo, String path, ComponentCoordinateExtractor extractor) {
        return fetchAndCache(repo, path, extractor, FetchOptions.defaults());
    }

    public Optional<FormatResponse> fetchAndCache(
            RepositoryConfig repo, String path, ComponentCoordinateExtractor extractor, FetchOptions options) {
        FetchOptions effective = options == null ? FetchOptions.defaults() : options;
        String url = getRemoteUrl(repo) + "/" + path;
        return fetchCoalesced(new Fetch(repo, path, url, effective.cachePathOr(path), effective, extractor));
    }

    /**
     * Fetches content from an explicit upstream URL (instead of constructing it from the repo's
     * remote URL + path). Used for PyPI proxy where download URLs point to a different host
     * (e.g., files.pythonhosted.org) than the index (pypi.org).
     *
     * @param repo       the proxy repository configuration
     * @param path       the local asset path to cache under
     * @param upstreamUrl the full upstream URL to fetch from
     * @param extractor  coordinate extractor for component creation
     * @return the format response with the fetched content
     */
    public FormatResponse fetchFromUrl(
            RepositoryConfig repo, String path, String upstreamUrl, ComponentCoordinateExtractor extractor) {
        return fetchFromUrl(repo, path, upstreamUrl, extractor, FetchOptions.defaults());
    }

    public FormatResponse fetchFromUrl(
            RepositoryConfig repo,
            String path,
            String upstreamUrl,
            ComponentCoordinateExtractor extractor,
            FetchOptions options) {
        return fetchCoalesced(new Fetch(repo, path, upstreamUrl, options.cachePathOr(path), options, extractor))
                .orElseGet(() -> new NotFoundResponse("Asset not found on remote: " + path));
    }

    /**
     * Makes sure that at most one request at a time fetches a given artifact.
     *
     * <p>A request that waited may find the blob gone again, when the cache was
     * invalidated or the entry replaced in the meantime. Or the fetching request gave up
     * sooner than this one has to. It then starts over; the bound only keeps a
     * permanently broken blob store from looping.
     */
    private Optional<FormatResponse> fetchCoalesced(Fetch fetch) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Running own = new Running();
            Running running = inFlightRequests.putIfAbsent(fetch.key(), own);
            if (running == null) {
                return fetchForAll(fetch, own);
            }
            log.debug("Coalescing proxy request for repo={} path={}", fetch.repo().name(), fetch.path());
            switch (awaitOutcome(running, fetch)) {
                case Outcome.Refused refused -> {
                    return Optional.of(refused.response());
                }
                case Outcome.KnownMissing ignored -> {
                    return Optional.empty();
                }
                case Outcome.GaveUp gaveUp -> {
                    if (UpstreamPatience.limit().isPresent()) {
                        UpstreamPatience.runOut();
                        return Optional.of(gaveUp.response());
                    }
                }
                case Outcome.Stored stored -> {
                    Optional<Blob> blob = open(stored.blobRef());
                    if (blob.isPresent()) {
                        return Optional.of(contentOf(stored, blob.get()));
                    }
                    log.debug("Blob {} was replaced before a waiting request could open it", stored.blobRef());
                }
            }
        }
        return Optional.of(new ErrorResponse(502, "Gave up after several attempts to fetch: " + fetch.path()));
    }

    /** Runs the fetch in this request and hands its outcome to everyone waiting for it. */
    private Optional<FormatResponse> fetchForAll(Fetch fetch, Running own) {
        try {
            Fetched fetched = fetch(fetch, own.answered());
            // Before the others are told, so that one that starts over does not meet this fetch again.
            inFlightRequests.remove(fetch.key(), own);
            own.outcome().complete(fetched.outcome());
            return switch (fetched.outcome()) {
                case Outcome.Refused refused -> Optional.of(refused.response());
                case Outcome.GaveUp gaveUp -> Optional.of(gaveUp.response());
                case Outcome.KnownMissing ignored -> Optional.empty();
                case Outcome.Stored stored -> Optional.of(contentOf(stored, fetched.blob()));
            };
        } catch (RuntimeException | Error e) {
            inFlightRequests.remove(fetch.key(), own);
            own.outcome().completeExceptionally(e);
            throw e;
        }
    }

    /**
     * Waits for the request that is fetching the artifact.
     *
     * <p>The wait is generous because the fetch itself cannot hang (every read has
     * a timeout) and because waiting is what the client wants: a large artifact on a
     * slow line simply takes longer. If the limit is reached anyway, the answer is
     * "not now, ask again". It must not be a 404 — Maven, among others, remembers
     * that and does not ask again for a day.
     *
     * <p>A group in a hurry also waits here no longer than its patience lasts, unless
     * the upstream has started to answer.
     */
    private Outcome awaitOutcome(Running running, Fetch fetch) {
        Optional<Duration> patience = UpstreamPatience.limit();
        if (patience.isPresent() && !startsWithin(patience.get(), running, fetch.repo())) {
            return new Outcome.GaveUp(tooSlow(fetch));
        }
        try {
            return running.outcome().get(coalescedWaitTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn("Gave up waiting after {} for the running fetch of repo={} path={}",
                    coalescedWaitTimeout, fetch.repo().name(), fetch.path());
            return new Outcome.Refused(stillFetching(fetch));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome.Refused(stillFetching(fetch));
        } catch (ExecutionException e) {
            throw new MegaRepoException(
                    "Fetch failed for repo=%s path=%s".formatted(fetch.repo().name(), fetch.path()), e.getCause());
        }
    }

    private boolean startsWithin(Duration patience, Running running, RepositoryConfig repo) {
        long start = upstreamAvailability.now();
        try {
            CompletableFuture.anyOf(running.answered(), running.outcome())
                    .get(patience.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            upstreamAvailability.tooSlow(repo, start);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return true; // It is over, and awaitOutcome reports how.
        }
    }

    private static FormatResponse tooSlow(Fetch fetch) {
        return new ErrorResponse(502, "The upstream of proxy repository '%s' takes long to answer for path: %s"
                .formatted(fetch.repo().name(), fetch.path()));
    }

    private static FormatResponse stillFetching(Fetch fetch) {
        return new ErrorResponseWithHeaders(
                503,
                "Still being fetched from upstream, try again: " + fetch.path(),
                Map.of("Retry-After", RETRY_AFTER_SECONDS),
                null);
    }

    private Fetched fetch(Fetch fetch, CompletableFuture<Void> answered) {
        RepositoryConfig repo = fetch.repo();
        String path = fetch.path();

        // Check blacklist before any remote fetch
        if (blacklistService.isBlacklisted(repo, path)) {
            log.info("Blacklisted artifact blocked for repo={} path={}", repo.name(), path);
            return Fetched.refused(new ErrorResponse(403, "Artifact is blacklisted: " + path));
        }

        if (negativeCacheService.isEnabled(repo)
                && negativeCacheService.isNegativelyCached(repo.id(), path)) {
            log.debug("Negative cache hit for repo={} path={}", repo.name(), path);
            return new Fetched(new Outcome.KnownMissing(), null);
        }

        try {
            RemoteHttpClient.RemoteResponse response = upstreamAvailability.ask(
                    repo, () -> fetchFromRemote(repo, fetch.url(), fetch.options().requestHeaders()));
            answered.complete(null);
            int status = response.statusCode();

            if (status == 200 && response.body() != null) {
                return store(fetch, response);
            }
            closeQuietly(response.body());

            if (status == 404 || status == 410) {
                log.debug("Remote {} for repo={} url={}", status, repo.name(), fetch.url());
                rememberMissing(repo, path);
                return Fetched.refused(new NotFoundResponse("Not found on upstream: " + path));
            }
            log.warn("Upstream returned status {}{} for repo={} url={}",
                    status, status == 200 ? " without a body" : "", repo.name(), fetch.url());
            return Fetched.refused(new ErrorResponse(502, describe(status, path)));
        } catch (UpstreamUnavailableException e) {
            log.debug("Not asking the upstream for repo={} path={}: {}", repo.name(), path, e.getMessage());
            return Fetched.refused(ErrorResponseWithHeaders.readable(502, e.getMessage()));
        } catch (UpstreamTooSlowException e) {
            log.debug("No longer waiting for the upstream for repo={} path={}", repo.name(), path);
            return new Fetched(new Outcome.GaveUp(tooSlow(fetch)), null);
        } catch (UpstreamTimeoutException e) {
            log.warn("Upstream timeout for repo={} path={}: {}", repo.name(), path, e.getMessage());
            return Fetched.refused(new ErrorResponse(502, "Upstream timeout for path: " + path));
        } catch (IOException e) {
            log.error("Failed to fetch from remote for repo={} path={}: {}", repo.name(), path, e.getMessage());
            return Fetched.refused(new ErrorResponse(502, "Failed to fetch from remote: " + e.getMessage()));
        }
    }

    private static String describe(int status, String path) {
        if (status == 200) {
            return "Upstream returned an empty response for path: " + path;
        }
        return status >= 500
                ? "Upstream server error (HTTP %d) for path: %s".formatted(status, path)
                : "Remote returned status %d for path: %s".formatted(status, path);
    }

    /** Best effort: without the entry the next request just asks the upstream again. */
    private void rememberMissing(RepositoryConfig repo, String path) {
        if (!negativeCacheService.isEnabled(repo)) {
            return;
        }
        try {
            negativeCacheService.cacheNegativeResult(
                    repo.id(), path, negativeCacheService.getNegativeCacheTtl(repo));
        } catch (RuntimeException e) {
            log.warn("Could not record the negative cache entry for repo={} path={}: {}",
                    repo.name(), path, e.getMessage());
        }
    }

    /**
     * Streams the upstream body into the blob store and records the asset.
     *
     * <p>Either both exist afterwards or neither does: a transfer that breaks off
     * never becomes a blob, and a blob whose asset could not be recorded is deleted
     * again.
     */
    private Fetched store(Fetch fetch, RemoteHttpClient.RemoteResponse response) throws IOException {
        RepositoryConfig repo = fetch.repo();
        long start = System.currentTimeMillis();
        BlobStore blobStore;
        BlobRef blobRef;
        String contentType = response.contentType();

        try (var upstream = new FailureRecordingStream(response.body())) {
            blobStore = blobStoreManager.get(repo.blobStoreName());
            try {
                if (fetch.options().rewriter() != null) {
                    RewrittenDocument document = rewrite(fetch, upstream.readAllBytes(), contentType);
                    contentType = document.contentType();
                    blobRef = write(blobStore, new ByteArrayInputStream(document.content()),
                            document.content().length, contentType);
                } else {
                    blobRef = write(blobStore, upstream, response.contentLength(), contentType);
                }
            } catch (RuntimeException e) {
                // The blob stores wrap whatever goes wrong while they copy. If it was the
                // upstream that broke off, say so; otherwise storing failed on our side.
                if (upstream.failure() != null) {
                    throw upstream.failure();
                }
                throw e;
            }
        }

        Blob blob = null;
        boolean recorded = false;
        try {
            blob = blobStore.get(blobRef).orElseThrow(() -> new MegaRepoException(
                    "Blob store '%s' lost a blob it just stored".formatted(repo.blobStoreName())));
            BlobProperties properties = blob.properties();
            recordAsset(fetch, blobRef, contentType, properties);
            recorded = true;

            log.debug("Cached remote asset for repo={} path={} size={}",
                    repo.name(), fetch.cachePath(), properties.size());
            logFetch(fetch, properties.size(), System.currentTimeMillis() - start);
            return new Fetched(new Outcome.Stored(blobRef, contentType, properties), blob);
        } finally {
            if (!recorded) {
                discard(blobStore, blobRef, blob);
            }
        }
    }

    private static BlobRef write(BlobStore blobStore, InputStream content, long length, String contentType) {
        Map<String, String> headers = Map.of("Content-Type", contentType);
        return length >= 0 ? blobStore.store(content, length, headers) : blobStore.store(content, headers);
    }

    private static RewrittenDocument rewrite(Fetch fetch, byte[] document, String contentType) {
        try {
            return fetch.options().rewriter().rewrite(document);
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to rewrite proxy metadata for repo={} path={}, caching it unchanged: {}",
                    fetch.repo().name(), fetch.path(), e.getMessage());
            return new RewrittenDocument(document, contentType);
        }
    }

    private static void discard(BlobStore blobStore, BlobRef blobRef, Blob openBlob) {
        try {
            if (openBlob != null) {
                openBlob.close();
            }
            blobStore.delete(blobRef);
        } catch (IOException | RuntimeException e) {
            log.warn("Could not remove blob {} after its asset could not be recorded: {}", blobRef, e.getMessage());
        }
    }

    private void recordAsset(Fetch fetch, BlobRef blobRef, String contentType, BlobProperties properties) {
        RepositoryConfig repo = fetch.repo();
        ComponentEntity component = fetch.extractor() == null
                ? null
                : fetch.extractor().extractFromPath(fetch.cachePath())
                        .map(coords -> componentRepository.findOrCreate(
                                repo.id(), repo.format(), coords.namespace(), coords.name(), coords.version()))
                        .orElse(null);
        try {
            saveAsset(fetch, component, blobRef, contentType, properties);
        } catch (DataIntegrityViolationException e) {
            // The row appeared between looking it up and inserting it. It is there now,
            // so the second pass updates it.
            saveAsset(fetch, component, blobRef, contentType, properties);
        }
    }

    private void saveAsset(
            Fetch fetch, ComponentEntity component, BlobRef blobRef, String contentType, BlobProperties properties) {
        RepositoryConfig repo = fetch.repo();
        Instant now = Instant.now();
        AssetEntity asset = assetRepository
                .findByRepositoryIdAndPath(repo.id(), fetch.cachePath())
                .orElseGet(() -> {
                    var newAsset = new AssetEntity();
                    newAsset.setRepositoryId(repo.id());
                    newAsset.setPath(fetch.cachePath());
                    newAsset.setFormat(repo.format());
                    newAsset.setCreatedAt(now);
                    return newAsset;
                });

        if (component != null) {
            asset.setComponentId(component.getId());
        }
        Map<String, String> checksums = properties.checksums();
        asset.setBlobRef(blobRef.toExternalForm());
        asset.setContentType(contentType);
        asset.setSize(properties.size());
        asset.setChecksumMd5(checksums.get("md5"));
        asset.setChecksumSha1(checksums.get("sha1"));
        asset.setChecksumSha256(checksums.get("sha256"));
        asset.setChecksumSha512(checksums.get("sha512"));
        asset.setCreatedBy("proxy");
        asset.setLastModified(now);
        asset.setUpdatedAt(now);
        assetRepository.save(asset);
    }

    /** An artifact that is stored and recorded is served, whether or not the audit log takes the entry. */
    private void logFetch(Fetch fetch, long size, long durationMs) {
        try {
            HttpServletRequest request = resolveCurrentRequest();
            String ip = request != null ? RepositoryRouter.clientIp(request) : null;
            String user = request != null ? RepositoryRouter.currentUser(request) : "anonymous";
            auditService.logProxyFetch(
                    user, fetch.repo().name(), fetch.path(), fetch.url(), fetch.repo().format(), size, ip, durationMs);
        } catch (RuntimeException e) {
            log.warn("Could not write the audit entry for the fetch of repo={} path={}: {}",
                    fetch.repo().name(), fetch.path(), e.getMessage());
        }
    }

    private Optional<Blob> open(BlobRef blobRef) {
        return blobStoreManager.get(blobRef.blobStoreName()).get(blobRef);
    }

    private static ContentResponse contentOf(Outcome.Stored stored, Blob blob) {
        return new ContentResponse(
                blob.inputStream(),
                stored.contentType(),
                stored.properties().size(),
                Map.of(),
                stored.properties().checksums());
    }

    /**
     * Returns the proxy repository's upstream base URL without a trailing slash.
     * Formats need this to recognise (and rewrite) upstream URLs embedded in metadata.
     */
    @SuppressWarnings("unchecked")
    public String getRemoteUrl(RepositoryConfig repo) {
        Object proxyObj = repo.attributes().get("proxy");
        if (proxyObj instanceof Map<?, ?> proxyMap) {
            Object url = proxyMap.get("remoteUrl");
            if (url instanceof String configured) {
                // This URL ends up in logs, audit entries and error messages.
                String s = SecretAttributes.withoutUserInfo(configured);
                // Strip trailing slash for consistent concatenation
                return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
            }
        }
        throw new IllegalStateException(
                "Proxy repository '%s' has no remoteUrl configured".formatted(repo.name()));
    }

    private RemoteHttpClient.RemoteResponse fetchFromRemote(
            RepositoryConfig repo, String fullUrl, Map<String, String> extraHeaders) throws IOException {
        Optional<ProxyAuth> auth = getProxyAuth(repo);
        Optional<RemoteHttpClient.HttpProxyConfig> httpProxy = getHttpProxyConfig(repo);
        Map<String, String> headers = extraHeaders == null ? Map.of() : extraHeaders;

        if (auth.isPresent() && httpProxy.isPresent()) {
            ProxyAuth credentials = auth.get();
            return remoteHttpClient.fetchWithAuthViaProxy(
                    fullUrl, credentials.username(), credentials.password(), httpProxy.get(), headers);
        } else if (auth.isPresent()) {
            ProxyAuth credentials = auth.get();
            return remoteHttpClient.fetchWithAuth(
                    fullUrl, credentials.username(), credentials.password(), headers);
        } else if (httpProxy.isPresent()) {
            return remoteHttpClient.fetchViaProxy(fullUrl, headers, httpProxy.get());
        }
        return remoteHttpClient.fetch(fullUrl, headers);
    }

    @SuppressWarnings("unchecked")
    private Optional<RemoteHttpClient.HttpProxyConfig> getHttpProxyConfig(RepositoryConfig repo) {
        Object proxyObj = repo.attributes().get("proxy");
        if (proxyObj instanceof Map<?, ?> proxyMap) {
            Object httpProxyObj = proxyMap.get("httpProxy");
            if (httpProxyObj instanceof Map<?, ?> httpProxyMap) {
                Object host = httpProxyMap.get("host");
                Object port = httpProxyMap.get("port");
                if (host instanceof String h && port != null) {
                    int p = port instanceof Number n ? n.intValue() : Integer.parseInt(port.toString());
                    Object username = httpProxyMap.get("username");
                    Object password = httpProxyMap.get("password");
                    if (username instanceof String u && password instanceof String pw) {
                        return Optional.of(new RemoteHttpClient.HttpProxyConfig(h, p, u, pw));
                    }
                    return Optional.of(new RemoteHttpClient.HttpProxyConfig(h, p));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Reads upstream authentication credentials from the repository's proxy attributes.
     * Supports two formats:
     * <ul>
     *   <li>{@code proxy.username} / {@code proxy.password} — simple flat format (preferred)</li>
     *   <li>{@code proxy.authentication.username} / {@code proxy.authentication.password} — nested format (backward compat)</li>
     * </ul>
     */
    @SuppressWarnings("unchecked")
    private Optional<ProxyAuth> getProxyAuth(RepositoryConfig repo) {
        Object proxyObj = repo.attributes().get("proxy");
        if (proxyObj instanceof Map<?, ?> proxyMap) {
            // Preferred: flat proxy.username / proxy.password
            Object username = proxyMap.get("username");
            Object password = proxyMap.get("password");
            if (username instanceof String u && !u.isBlank() && password instanceof String p) {
                return Optional.of(new ProxyAuth(u, p));
            }

            // Backward compat: nested proxy.authentication.username / proxy.authentication.password
            Object authObj = proxyMap.get("authentication");
            if (authObj instanceof Map<?, ?> authMap) {
                Object authUsername = authMap.get("username");
                Object authPassword = authMap.get("password");
                if (authUsername instanceof String u2 && authPassword instanceof String p2) {
                    return Optional.of(new ProxyAuth(u2, p2));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Closes an upstream response body, tolerating a {@code null} stream.
     *
     * <p>The JDK {@link java.net.http.HttpClient} normally yields a non-null (possibly empty)
     * body for every status code. However, when fetching through a forward HTTP proxy, certain
     * proxy-mediated responses (e.g. {@code 407 Proxy Authentication Required}, proxy-injected
     * error pages, or some redirect/tunnel edge cases) can surface a {@code RemoteResponse} whose
     * {@code body()} is {@code null}. Guarding here keeps the error-handling branches from turning
     * a clean non-2xx upstream status into an internal {@code 500} NPE.
     */
    private static void closeQuietly(InputStream body) {
        if (body == null) {
            return;
        }
        try {
            body.close();
        } catch (IOException e) {
            log.debug("Failed to close upstream response body: {}", e.getMessage());
        }
    }

    private HttpServletRequest resolveCurrentRequest() {
        try {
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                return attrs.getRequest();
            }
        } catch (Exception e) {
            log.debug("Could not resolve current request for audit log", e);
        }
        return null;
    }

    private record ProxyAuth(String username, String password) {}

    /**
     * Remembers a failure to read from the upstream, so that it can be told apart
     * from a failure to write to the blob store once both arrive in one exception.
     */
    private static final class FailureRecordingStream extends FilterInputStream {

        private IOException failure;

        FailureRecordingStream(InputStream upstream) {
            super(upstream);
        }

        IOException failure() {
            return failure;
        }

        @Override
        public int read() throws IOException {
            try {
                return super.read();
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            try {
                return super.read(buffer, offset, length);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }
    }
}
