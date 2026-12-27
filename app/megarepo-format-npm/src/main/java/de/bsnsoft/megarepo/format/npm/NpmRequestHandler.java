package de.bsnsoft.megarepo.format.npm;

import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.npm.proxy.NpmProxyUrlRewriter;
import de.bsnsoft.megarepo.format.npm.publish.NpmPublishHandler;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMaintenance;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMetadataBuilder;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class NpmRequestHandler implements FormatRequestHandler {

    private static final Logger log = LoggerFactory.getLogger(NpmRequestHandler.class);
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /** The media type npm and pnpm use to request the abbreviated packument. */
    static final String ABBREVIATED_MEDIA_TYPE = NpmPackageMetadataBuilder.ABBREVIATED_MEDIA_TYPE;

    /**
     * Cache-path prefix for the abbreviated packument. The full and abbreviated documents are
     * different representations of the same package and must never overwrite one another —
     * a client asking for the full document would otherwise receive one stripped of
     * {@code readme}, {@code repository} and friends. npm package names cannot begin with a dot,
     * so this prefix can never collide with a real request path.
     */
    static final String ABBREVIATED_CACHE_PREFIX = ".npm-abbreviated/";

    /** {@code -/package/{name}/dist-tags} and {@code -/package/{name}/dist-tags/{tag}} */
    private static final Pattern DIST_TAGS_PATH =
            Pattern.compile("-/package/(@[^/]+/[^/]+|[^/@][^/]*)/dist-tags(?:/([^/]+))?");

    /** {@code {package or tarball}/-rev/{revision}}, how npm addresses what it changes or deletes. */
    private static final Pattern REVISION_PATH = Pattern.compile("(.+)/-rev/([^/]+)");

    private final AssetJpaRepository assetRepository;
    private final BlobStoreManager blobStoreManager;
    private final NpmPackageMetadataBuilder metadataBuilder;
    private final NpmPublishHandler publishHandler;
    private final NpmPackageMaintenance maintenance;
    private final NpmCoordinateExtractor coordinateExtractor;
    private final NpmProxyUrlRewriter proxyUrlRewriter;

    @Autowired(required = false)
    private ProxyFetchService proxyFetchService;

    @Autowired(required = false)
    private ProxyCacheChecker proxyCacheChecker;

    @Autowired(required = false)
    private DownloadTracker downloadTracker;

    public NpmRequestHandler(
            AssetJpaRepository assetRepository,
            BlobStoreManager blobStoreManager,
            NpmPackageMetadataBuilder metadataBuilder,
            NpmPublishHandler publishHandler,
            NpmPackageMaintenance maintenance,
            NpmCoordinateExtractor coordinateExtractor,
            NpmProxyUrlRewriter proxyUrlRewriter) {
        this.assetRepository = assetRepository;
        this.blobStoreManager = blobStoreManager;
        this.metadataBuilder = metadataBuilder;
        this.publishHandler = publishHandler;
        this.maintenance = maintenance;
        this.coordinateExtractor = coordinateExtractor;
        this.proxyUrlRewriter = proxyUrlRewriter;
    }

    @Override
    public FormatResponse handleHostedGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        if (isTarballPath(path)) {
            return lookupAsset(repo, path);
        }

        Matcher distTags = DIST_TAGS_PATH.matcher(path);
        if (distTags.matches() && distTags.group(2) == null) {
            return maintenance.listDistTags(repo, decode(distTags.group(1)));
        }

        // Metadata request: package name lookup
        String packageName = extractPackageName(path);
        if (packageName == null || packageName.isBlank()) {
            return new NotFoundResponse("Invalid package path: " + path);
        }

        return metadataBuilder.buildMetadata(
                repo, packageName, repositoryUrl(repo, request) + "/", wantsAbbreviatedMetadata(request));
    }

    @Override
    public FormatResponse handleHostedPut(RepositoryConfig repo, String path, HttpServletRequest request) {
        Matcher distTags = DIST_TAGS_PATH.matcher(path);
        if (distTags.matches() && distTags.group(2) != null) {
            return maintenance.setDistTag(repo, decode(distTags.group(1)), decode(distTags.group(2)), request);
        }

        // PUT {name}/-rev/{revision} sends the same document as PUT {name}, which carries the
        // revision in its body as well.
        Matcher revision = REVISION_PATH.matcher(path);
        String packageName = extractPackageName(revision.matches() ? revision.group(1) : path);
        if (packageName == null || packageName.isBlank()) {
            return new FormatResponse.ErrorResponse(400, "Invalid package path: " + path);
        }

        return publishHandler.handlePublish(repo, packageName, request);
    }

    @Override
    public FormatResponse handleHostedDelete(RepositoryConfig repo, String path, HttpServletRequest request) {
        Matcher distTags = DIST_TAGS_PATH.matcher(path);
        if (distTags.matches() && distTags.group(2) != null) {
            return maintenance.removeDistTag(repo, decode(distTags.group(1)), decode(distTags.group(2)));
        }

        Matcher revision = REVISION_PATH.matcher(path);
        if (revision.matches() && !isTarballPath(revision.group(1))) {
            return maintenance.unpublish(repo, revision.group(1), revision.group(2));
        }
        return maintenance.unpublishVersion(repo, revision.matches() ? revision.group(1) : path);
    }

    @Override
    public FormatResponse handleProxyGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        // Tarballs are content-addressable and immutable: cache under the request path and
        // serve the bytes verbatim.
        if (isTarballPath(path)) {
            Optional<AssetEntity> cachedAsset = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
            if (cachedAsset.isPresent() && cachedAsset.get().getBlobRef() != null) {
                AssetEntity asset = cachedAsset.get();
                boolean expired = proxyCacheChecker != null && proxyCacheChecker.isExpired(asset, repo);
                if (!expired) {
                    FormatResponse cached = serveCachedAsset(repo, asset);
                    if (!cached.isNotFound()) {
                        log.debug("npm proxy cache hit for repo={} path={}", repo.name(), path);
                        RepositoryMetrics.countCacheHit();
                        return cached;
                    }
                    // The row outlived its blob. The upstream still has the tarball.
                }
            }

            if (proxyFetchService == null) {
                return lookupAsset(repo, path);
            }

            Optional<FormatResponse> fetched = proxyFetchService.fetchAndCache(repo, path, coordinateExtractor);
            if (fetched.isEmpty()) {
                return new NotFoundResponse("Asset not found on remote: " + path);
            }
            return serveStaleOnUpstreamError(repo, path, fetched.get(), cachedAsset, false, request);
        }

        return handleProxyMetadata(repo, path, request);
    }

    /**
     * Serves an npm packument from a proxy repository.
     *
     * <p>Two things happen here that plain pass-through caching does not do:
     *
     * <ul>
     *   <li>The client's preference for the <em>abbreviated</em> packument
     *       ({@code application/vnd.npm.install-v1+json}) is forwarded upstream. npm and pnpm ask
     *       for it on every install, and it is far smaller than the full document — for
     *       {@code @typescript-eslint/parser}, 8.4 MB against 15.7 MB, and 2.5 MB once gzipped.
     *       The two representations are cached separately so neither can be served in place of
     *       the other: a client asking for the full document must not receive one stripped of
     *       {@code readme} and {@code repository}.
     *   <li>{@code dist.tarball} URLs are rewritten to point back at this repository, so package
     *       downloads actually flow through the proxy and get cached and registered as components.
     * </ul>
     */
    private FormatResponse handleProxyMetadata(RepositoryConfig repo, String path, HttpServletRequest request) {
        boolean abbreviated = wantsAbbreviatedMetadata(request);
        String cachePath = abbreviated ? ABBREVIATED_CACHE_PREFIX + path : path;

        Optional<AssetEntity> cachedAsset = assetRepository.findByRepositoryIdAndPath(repo.id(), cachePath);
        if (cachedAsset.isPresent() && cachedAsset.get().getBlobRef() != null) {
            AssetEntity asset = cachedAsset.get();
            boolean expired = proxyCacheChecker != null && proxyCacheChecker.isMetadataExpired(asset, repo);
            if (!expired) {
                FormatResponse cached = serveRewrittenMetadata(repo, asset, request);
                if (!cached.isNotFound()) {
                    log.debug("npm proxy metadata cache hit for repo={} path={}", repo.name(), path);
                    RepositoryMetrics.countCacheHit();
                    return cached;
                }
            }
        }

        if (proxyFetchService == null) {
            return lookupAsset(repo, cachePath);
        }

        Map<String, String> upstreamHeaders =
                abbreviated ? Map.of("Accept", ABBREVIATED_MEDIA_TYPE) : Map.of();
        Optional<FormatResponse> fetched = proxyFetchService.fetchAndCache(
                repo,
                path,
                coordinateExtractor,
                new ProxyFetchService.FetchOptions(upstreamHeaders, cachePath));

        if (fetched.isEmpty()) {
            return new NotFoundResponse("Asset not found on remote: " + path);
        }
        return serveStaleOnUpstreamError(repo, path, fetched.get(), cachedAsset, true, request);
    }

    /**
     * Applies stale-while-revalidate: when upstream failed but a previously cached copy exists,
     * that copy is served instead of the error. Metadata is rewritten on the way out.
     */
    private FormatResponse serveStaleOnUpstreamError(
            RepositoryConfig repo,
            String path,
            FormatResponse response,
            Optional<AssetEntity> staleCandidate,
            boolean isMetadata,
            HttpServletRequest request) {
        if (response.isServerError()
                && staleCandidate.isPresent()
                && staleCandidate.get().getBlobRef() != null) {
            FormatResponse stale = isMetadata
                    ? serveRewrittenMetadata(repo, staleCandidate.get(), request)
                    : serveCachedAsset(repo, staleCandidate.get());
            if (!stale.isNotFound()) {
                log.info("Upstream unavailable, serving stale cache for repo={} path={}", repo.name(), path);
                return stale;
            }
        }
        if (isMetadata && response instanceof ContentResponse content) {
            return rewriteMetadata(repo, content, request);
        }
        return response;
    }

    /**
     * Loads a cached packument and rewrites its tarball URLs for the current request.
     *
     * <p>The blob deliberately holds the <em>unmodified</em> upstream document and rewriting
     * happens per request. That keeps the cache independent of the host name a client used to
     * reach MegaRepo, so the same cached entry stays correct behind a rename, an extra vhost,
     * or a reverse proxy.
     */
    private FormatResponse serveRewrittenMetadata(
            RepositoryConfig repo, AssetEntity asset, HttpServletRequest request) {
        FormatResponse cached = serveCachedAsset(repo, asset);
        if (cached instanceof ContentResponse content) {
            return rewriteMetadata(repo, content, request);
        }
        return cached;
    }

    private FormatResponse rewriteMetadata(
            RepositoryConfig repo, ContentResponse content, HttpServletRequest request) {
        if (proxyUrlRewriter == null || proxyFetchService == null) {
            return content;
        }
        try (InputStream in = content.content()) {
            byte[] raw = in.readAllBytes();
            String remoteUrl = proxyFetchService.getRemoteUrl(repo);
            NpmProxyUrlRewriter.RewriteResult result = proxyUrlRewriter.rewrite(
                    raw, remoteUrl, repositoryUrl(repo, request));
            log.debug(
                    "Rewrote {} tarball URL(s) through repo={} for npm proxy metadata",
                    result.rewrittenCount(),
                    repo.name());

            // No checksum headers: the served body differs from the cached blob, so the stored
            // digests would describe the wrong bytes.
            return new ContentResponse(
                    new ByteArrayInputStream(result.content()),
                    "application/json",
                    result.content().length,
                    Map.of(),
                    Map.of());
        } catch (Exception e) {
            log.warn("Failed to rewrite npm proxy metadata for repo={}: {}", repo.name(), e.getMessage());
            return content;
        }
    }

    /**
     * Detects the abbreviated-packument request npm and pnpm send on every install.
     */
    static boolean wantsAbbreviatedMetadata(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String accept = request.getHeader("Accept");
        return accept != null && accept.toLowerCase(Locale.ROOT).contains(ABBREVIATED_MEDIA_TYPE);
    }

    @Override
    public FormatResponse handleGroupGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        // Group logic is handled by GroupHandler in the router.
        // This method serves as fallback: just do local cache lookup.
        return lookupAsset(repo, path);
    }

    @Override
    public boolean isMetadataPath(String path) {
        return !isTarballPath(path);
    }

    /**
     * Packuments are not merged: the first member that has the package answers. With the
     * hosted member first, the public registry is not even asked for an internal package.
     */
    @Override
    public boolean isFirstHitMetadata(String path) {
        return true;
    }

    @Override
    public Optional<FormatResponse> mergeMetadata(
            RepositoryConfig groupRepo, String path, List<FormatResponse> memberResponses) {
        // npm metadata merging could be implemented for group repositories
        // For now, return the first successful response
        return Optional.empty();
    }

    private static String decode(String segment) {
        return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    private boolean isTarballPath(String path) {
        if (path == null) {
            return false;
        }
        // Matches: -/pkg-1.0.0.tgz, /-/pkg-1.0.0.tgz, @scope/pkg/-/pkg-1.0.0.tgz
        return (path.contains("/-/") || path.startsWith("-/")) && path.endsWith(".tgz");
    }

    /**
     * Extracts the npm package name from the request path.
     * Examples:
     * - "lodash" -> "lodash"
     * - "@scope/package" -> "@scope/package"
     * - "@scope/package/-/package-1.0.0.tgz" -> "@scope/package"
     * - "-/lodash-1.0.0.tgz" -> null (tarball paths should not be used for publish)
     */
    String extractPackageName(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }

        String normalized = path.startsWith("/") ? path.substring(1) : path;
        if (normalized.isEmpty() || normalized.equals("-")) {
            return null;
        }

        // If it starts with "-/", this is a tarball path without a package context
        if (normalized.startsWith("-/")) {
            return null;
        }

        // For scoped packages: @scope/name or @scope/name/-/...
        if (normalized.startsWith("@")) {
            int tarballSeparator = normalized.indexOf("/-/");
            if (tarballSeparator >= 0) {
                return normalized.substring(0, tarballSeparator);
            }
            // Just @scope/name
            return normalized;
        }

        // For unscoped packages: name or name/-/...
        int tarballSeparator = normalized.indexOf("/-/");
        if (tarballSeparator >= 0) {
            return normalized.substring(0, tarballSeparator);
        }

        // Remove trailing slash if present
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }

        // Simple package name (no slashes expected for unscoped)
        if (!normalized.contains("/")) {
            return normalized;
        }

        return null;
    }

    /**
     * The address the client uses. Through a group that is the group's: a client has
     * credentials for the repository it is configured with, not for the members behind it.
     */
    private String repositoryUrl(RepositoryConfig repo, HttpServletRequest request) {
        return resolveBaseUrl(request) + "/repository/" + RepositoryRouter.requestedRepository(request, repo);
    }

    private String resolveBaseUrl(HttpServletRequest request) {
        String scheme = request.getScheme();
        String serverName = request.getServerName();
        int serverPort = request.getServerPort();

        // Check for forwarded headers
        String forwardedProto = request.getHeader("X-Forwarded-Proto");
        String forwardedHost = request.getHeader("X-Forwarded-Host");

        if (forwardedProto != null) {
            scheme = forwardedProto;
        }
        if (forwardedHost != null) {
            serverName = forwardedHost;
            serverPort = -1; // host header may include port
        }

        if (serverPort == 80 || serverPort == 443 || serverPort <= 0) {
            return scheme + "://" + serverName;
        }
        return scheme + "://" + serverName + ":" + serverPort;
    }

    private FormatResponse lookupAsset(RepositoryConfig repo, String path) {
        Optional<AssetEntity> assetOpt = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
        if (assetOpt.isEmpty()) {
            return new NotFoundResponse("Asset not found: " + path);
        }

        AssetEntity asset = assetOpt.get();
        if (asset.getBlobRef() == null) {
            return new NotFoundResponse("Asset has no content: " + path);
        }

        return serveCachedAsset(repo, asset);
    }

    private FormatResponse serveCachedAsset(RepositoryConfig repo, AssetEntity asset) {
        BlobRef blobRef = BlobRef.parse(asset.getBlobRef());
        BlobStore blobStore = blobStoreManager.get(repo.blobStoreName());
        Optional<Blob> blobOpt = blobStore.get(blobRef);

        if (blobOpt.isEmpty()) {
            return new NotFoundResponse("Blob not found for cached asset: " + asset.getPath());
        }

        Blob blob = blobOpt.get();
        if (downloadTracker != null) {
            downloadTracker.recordDownload(asset);
        }

        String contentType = asset.getContentType() != null ? asset.getContentType() : DEFAULT_CONTENT_TYPE;
        long size = asset.getSize() != null ? asset.getSize() : blob.properties().size();

        Map<String, String> checksums = buildChecksumMap(asset);
        return new ContentResponse(blob.inputStream(), contentType, size, Map.of(), checksums);
    }

    private Map<String, String> buildChecksumMap(AssetEntity asset) {
        Map<String, String> checksums = new HashMap<>();
        if (asset.getChecksumMd5() != null) {
            checksums.put("md5", asset.getChecksumMd5());
        }
        if (asset.getChecksumSha1() != null) {
            checksums.put("sha1", asset.getChecksumSha1());
        }
        if (asset.getChecksumSha256() != null) {
            checksums.put("sha256", asset.getChecksumSha256());
        }
        if (asset.getChecksumSha512() != null) {
            checksums.put("sha512", asset.getChecksumSha512());
        }
        return checksums;
    }
}
