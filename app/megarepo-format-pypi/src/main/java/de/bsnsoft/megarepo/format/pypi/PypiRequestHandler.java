package de.bsnsoft.megarepo.format.pypi;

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
import de.bsnsoft.megarepo.format.pypi.naming.PythonNameNormalizer;
import de.bsnsoft.megarepo.format.pypi.simple.PypiProxyUrlRewriter;
import de.bsnsoft.megarepo.format.pypi.simple.SimpleIndexGenerator;
import de.bsnsoft.megarepo.format.pypi.simple.SimplePackagePageGenerator;
import de.bsnsoft.megarepo.format.pypi.upload.PypiUploadHandler;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService.FetchOptions;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService.RewrittenDocument;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class PypiRequestHandler implements FormatRequestHandler {

    private static final PythonNameNormalizer NAMES = new PythonNameNormalizer();
    private static final Logger log = LoggerFactory.getLogger(PypiRequestHandler.class);
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private static final String ATTR_UPSTREAM_URL = "upstreamUrl";

    private final AssetJpaRepository assetRepository;
    private final BlobStoreManager blobStoreManager;
    private final SimpleIndexGenerator simpleIndexGenerator;
    private final SimplePackagePageGenerator simplePackagePageGenerator;
    private final PypiUploadHandler uploadHandler;
    private final PypiCoordinateExtractor coordinateExtractor;
    private final PypiProxyUrlRewriter proxyUrlRewriter;

    @Autowired(required = false)
    private ProxyFetchService proxyFetchService;

    @Autowired(required = false)
    private ProxyCacheChecker proxyCacheChecker;

    @Autowired(required = false)
    private DownloadTracker downloadTracker;

    public PypiRequestHandler(
            AssetJpaRepository assetRepository,
            BlobStoreManager blobStoreManager,
            SimpleIndexGenerator simpleIndexGenerator,
            SimplePackagePageGenerator simplePackagePageGenerator,
            PypiUploadHandler uploadHandler,
            PypiCoordinateExtractor coordinateExtractor,
            PypiProxyUrlRewriter proxyUrlRewriter) {
        this.assetRepository = assetRepository;
        this.blobStoreManager = blobStoreManager;
        this.simpleIndexGenerator = simpleIndexGenerator;
        this.simplePackagePageGenerator = simplePackagePageGenerator;
        this.uploadHandler = uploadHandler;
        this.coordinateExtractor = coordinateExtractor;
        this.proxyUrlRewriter = proxyUrlRewriter;
    }

    @Override
    public FormatResponse handleHostedGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        return routeGet(repo, path);
    }

    @Override
    public FormatResponse handleHostedPut(RepositoryConfig repo, String path, HttpServletRequest request) {
        // PyPI uses POST with multipart form data for uploads (twine).
        // The router dispatches write operations via handleHostedPut.
        return uploadHandler.handleUpload(repo, request);
    }

    @Override
    public FormatResponse handleHostedDelete(RepositoryConfig repo, String path, HttpServletRequest request) {
        Optional<AssetEntity> assetOpt = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
        if (assetOpt.isEmpty()) {
            return new NotFoundResponse("Asset not found: " + path);
        }

        AssetEntity asset = assetOpt.get();

        if (asset.getBlobRef() != null) {
            BlobRef blobRef = BlobRef.parse(asset.getBlobRef());
            BlobStore blobStore = blobStoreManager.get(repo.blobStoreName());
            blobStore.delete(blobRef);
        }

        assetRepository.delete(asset);

        return new ContentResponse(InputStream.nullInputStream(), "application/json", 0, Map.of(), Map.of());
    }

    /** {@code simple/foo-bar/}, however the client writes the name and whether it adds the slash. */
    @Override
    public String routingPath(String path) {
        String decoded = UriUtils.decode(path, StandardCharsets.UTF_8);
        String[] segments = Arrays.stream(decoded.split("/")).filter(part -> !part.isEmpty()).toArray(String[]::new);
        if (segments.length == 0 || !segments[0].equals("simple")) {
            return path;
        }
        if (segments.length > 1) {
            segments[1] = NAMES.normalize(segments[1]);
        }
        return String.join("/", segments) + "/";
    }

    @Override
    public FormatResponse handleProxyGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        String normalized = path.startsWith("/") ? path.substring(1) : path;

        // Package download: check for stored upstream URL and fetch from there
        if (normalized.startsWith("packages/")) {
            return handleProxyPackageDownload(repo, normalized);
        }

        // Check local cache first
        Optional<AssetEntity> cachedAsset = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
        if (cachedAsset.isPresent() && cachedAsset.get().getBlobRef() != null) {
            AssetEntity asset = cachedAsset.get();
            boolean expired;
            if (isMetadataPath(path)) {
                expired = proxyCacheChecker != null && proxyCacheChecker.isMetadataExpired(asset, repo);
            } else {
                expired = proxyCacheChecker != null && proxyCacheChecker.isExpired(asset, repo);
            }
            if (!expired) {
                FormatResponse cached = serveCachedAsset(repo, asset);
                if (!cached.isNotFound()) {
                    log.debug("PyPI proxy cache hit for repo={} path={}", repo.name(), path);
                    RepositoryMetrics.countCacheHit();
                    return cached;
                }
                // The row outlived its blob. The upstream still has the document.
            }
            log.debug("PyPI proxy cache expired or unreadable for repo={} path={}", repo.name(), path);
        }

        // Delegate to ProxyFetchService for remote fetch
        if (proxyFetchService != null) {
            // Links in simple index pages are rewritten before the page is cached, so that
            // downloads go through MegaRepo
            FetchOptions options = isMetadataPath(path)
                    ? FetchOptions.rewriting(page -> rewriteSimplePage(repo, page))
                    : FetchOptions.defaults();
            return staleOr(repo, cachedAsset, proxyFetchService.fetchFromUrl(
                    repo, path, upstreamUrl(repo, path), coordinateExtractor, options));
        }

        // Fallback: local lookup
        return lookupAsset(repo, path);
    }

    /**
     * Where the upstream has this path. The remote URL may name the site
     * ({@code https://pypi.org/}) or, the way pip is configured, the index itself
     * ({@code https://pypi.org/simple/}). The paths clients ask for start with
     * {@code simple/} already, so it must not appear twice.
     */
    private String upstreamUrl(RepositoryConfig repo, String path) {
        String remoteUrl = proxyFetchService.getRemoteUrl(repo);
        String site = remoteUrl.endsWith("/simple")
                ? remoteUrl.substring(0, remoteUrl.length() - "/simple".length())
                : remoteUrl;
        return site + "/" + path;
    }

    /**
     * Stale-while-revalidate: if the upstream could not answer but an expired copy is
     * cached, that copy is served.
     */
    private FormatResponse staleOr(
            RepositoryConfig repo, Optional<AssetEntity> cachedAsset, FormatResponse response) {
        if (response.isServerError()
                && cachedAsset.isPresent()
                && cachedAsset.get().getBlobRef() != null) {
            FormatResponse stale = serveCachedAsset(repo, cachedAsset.get());
            if (!stale.isNotFound()) {
                log.info("Upstream unavailable, serving stale cache for repo={} path={}",
                        repo.name(), cachedAsset.get().getPath());
                return stale;
            }
        }
        return response;
    }

    @Override
    public FormatResponse handleGroupGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        // Group logic is handled by GroupHandler in the router.
        // This method serves as fallback: just do local cache lookup.
        return routeGet(repo, path);
    }

    @Override
    public boolean isMetadataPath(String path) {
        if (path == null) {
            return false;
        }
        String normalized = path.startsWith("/") ? path.substring(1) : path;
        return normalized.equals("simple")
                || normalized.equals("simple/")
                || normalized.startsWith("simple/");
    }

    /** Simple index pages are not merged: the first member that has the page answers. */
    @Override
    public boolean isFirstHitMetadata(String path) {
        return true;
    }

    @Override
    public Optional<FormatResponse> mergeMetadata(
            RepositoryConfig groupRepo, String path, List<FormatResponse> memberResponses) {
        // PyPI simple index merging is complex; for now, return empty to let the router
        // fall back to first-hit behavior
        return Optional.empty();
    }

    /**
     * Replaces the upstream download URLs in a simple index page with relative paths
     * through MegaRepo, and remembers where each file really is: package files live on
     * another host than the index (files.pythonhosted.org), which cannot be derived
     * from the download path later.
     */
    private RewrittenDocument rewriteSimplePage(RepositoryConfig repo, byte[] upstreamPage) {
        PypiProxyUrlRewriter.RewriteResult result =
                proxyUrlRewriter.rewrite(new String(upstreamPage, StandardCharsets.UTF_8));
        storeUpstreamUrlMappings(repo, result.urlMappings());
        return new RewrittenDocument(
                result.rewrittenHtml().getBytes(StandardCharsets.UTF_8), "text/html;charset=utf-8");
    }

    /**
     * Stores the mapping of package filename to original upstream URL as asset attributes.
     * Creates placeholder asset entries (without blobs) that will be populated when
     * the actual package is downloaded.
     */
    private void storeUpstreamUrlMappings(RepositoryConfig repo, Map<String, String> urlMappings) {
        for (Map.Entry<String, String> entry : urlMappings.entrySet()) {
            String assetPath = "packages/" + entry.getKey();
            try {
                storeUpstreamUrl(repo, assetPath, entry.getValue());
            } catch (DataIntegrityViolationException e) {
                // The page is also reachable under other spellings of the project name, and
                // such a request created the row in the meantime. Now it can be updated.
                storeUpstreamUrl(repo, assetPath, entry.getValue());
            }
        }
        log.debug("Stored {} upstream URL mappings for repo={}", urlMappings.size(), repo.name());
    }

    private void storeUpstreamUrl(RepositoryConfig repo, String assetPath, String upstreamUrl) {
        Instant now = Instant.now();
        AssetEntity asset = assetRepository
                .findByRepositoryIdAndPath(repo.id(), assetPath)
                .orElseGet(() -> {
                    // Placeholder without content until the file is downloaded
                    var placeholder = new AssetEntity();
                    placeholder.setRepositoryId(repo.id());
                    placeholder.setPath(assetPath);
                    placeholder.setFormat(repo.format());
                    placeholder.setCreatedAt(now);
                    placeholder.setLastModified(now);
                    placeholder.setCreatedBy("proxy");
                    return placeholder;
                });
        if (upstreamUrl.equals(getUpstreamUrl(asset))) {
            // The usual case when a page is refreshed. Writing the row back anyway would
            // race with a download of the file, which fills in the same row.
            return;
        }
        Map<String, Object> attributes = new HashMap<>(asset.getAttributes());
        attributes.put(ATTR_UPSTREAM_URL, upstreamUrl);
        asset.setAttributes(attributes);
        asset.setUpdatedAt(now);
        assetRepository.save(asset);
    }

    /**
     * Handles proxy package download by fetching from the stored upstream URL.
     * If the package is already cached, serves from cache. Otherwise, fetches
     * from the original upstream URL (e.g., files.pythonhosted.org), caches it,
     * and serves it.
     */
    private FormatResponse handleProxyPackageDownload(RepositoryConfig repo, String path) {
        // Check cache first
        Optional<AssetEntity> cachedAsset = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
        if (cachedAsset.isPresent()) {
            AssetEntity asset = cachedAsset.get();

            // If blob exists and not expired, serve from cache
            if (asset.getBlobRef() != null) {
                boolean expired = proxyCacheChecker != null && proxyCacheChecker.isExpired(asset, repo);
                if (!expired) {
                    FormatResponse cached = serveCachedAsset(repo, asset);
                    if (!cached.isNotFound()) {
                        log.debug("PyPI proxy package cache hit for repo={} path={}", repo.name(), path);
                        RepositoryMetrics.countCacheHit();
                        return cached;
                    }
                    // The row outlived its blob. The upstream still has the file.
                }
            }

            // Get the upstream URL from asset attributes
            String upstreamUrl = getUpstreamUrl(asset);
            if (upstreamUrl != null && proxyFetchService != null) {
                log.debug("Fetching PyPI package from upstream: {}", upstreamUrl);
                return staleOr(repo, cachedAsset, fetchPackageFromUpstream(repo, path, upstreamUrl));
            }
        }

        // No cached asset with upstream URL - try standard proxy fetch as fallback
        if (proxyFetchService != null) {
            return staleOr(repo, cachedAsset, proxyFetchService.fetchFromUrl(
                    repo, path, upstreamUrl(repo, path), coordinateExtractor));
        }

        return new NotFoundResponse("Package not found: " + path);
    }

    /**
     * Fetches a package file directly from the upstream URL, caches it, and serves it.
     */
    private FormatResponse fetchPackageFromUpstream(RepositoryConfig repo, String path, String upstreamUrl) {
        return proxyFetchService.fetchFromUrl(repo, path, upstreamUrl, coordinateExtractor);
    }

    @SuppressWarnings("unchecked")
    private String getUpstreamUrl(AssetEntity asset) {
        Map<String, Object> attrs = asset.getAttributes();
        if (attrs != null) {
            Object url = attrs.get(ATTR_UPSTREAM_URL);
            if (url instanceof String s) {
                return s;
            }
        }
        return null;
    }

    private FormatResponse routeGet(RepositoryConfig repo, String path) {
        if (path == null || path.isBlank()) {
            return new NotFoundResponse("Empty path");
        }

        String normalized = path.startsWith("/") ? path.substring(1) : path;

        // Simple index: /simple/ or /simple
        if (normalized.equals("simple") || normalized.equals("simple/")) {
            return simpleIndexGenerator.generate(repo);
        }

        // Package page: /simple/{package}/ or /simple/{package}
        if (normalized.startsWith("simple/")) {
            String remainder = normalized.substring("simple/".length());
            // Strip trailing slash
            String packageName = remainder.endsWith("/") ? remainder.substring(0, remainder.length() - 1) : remainder;
            if (!packageName.isEmpty() && !packageName.contains("/")) {
                return simplePackagePageGenerator.generate(repo, packageName);
            }
        }

        // Package download: /packages/{filename}
        if (normalized.startsWith("packages/")) {
            return lookupAsset(repo, normalized);
        }

        return new NotFoundResponse("Not found: " + path);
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
