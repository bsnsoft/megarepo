package de.bsnsoft.megarepo.format.raw;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class RawRequestHandler implements FormatRequestHandler {

    private static final Logger log = LoggerFactory.getLogger(RawRequestHandler.class);
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private final AssetJpaRepository assetRepository;
    private final AssetStore assetStore;
    private final RawCoordinateExtractor coordinateExtractor;

    @Autowired(required = false)
    private ProxyFetchService proxyFetchService;

    @Autowired(required = false)
    private ProxyCacheChecker proxyCacheChecker;

    public RawRequestHandler(
            AssetJpaRepository assetRepository,
            AssetStore assetStore,
            RawCoordinateExtractor coordinateExtractor) {
        this.assetRepository = assetRepository;
        this.assetStore = assetStore;
        this.coordinateExtractor = coordinateExtractor;
    }

    @Override
    public FormatResponse handleHostedGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        return lookupAsset(repo, path);
    }

    @Override
    public FormatResponse handleHostedPut(RepositoryConfig repo, String path, HttpServletRequest request) {
        Optional<ComponentCoordinates> coordinates = coordinateExtractor.extractFromPath(path);
        if (coordinates.isEmpty()) {
            return new ErrorResponse(400, "Invalid path: " + path);
        }
        try {
            return assetStore.store(new AssetUpload(repo, request.getRemoteUser(), request.getRemoteAddr())
                    .component(coordinates.get())
                    .identifiedByDigest()
                    .file(path, determineContentType(request, path), BlobContent.of(request.getInputStream())));
        } catch (IOException e) {
            return new ErrorResponse(500, "Failed to read upload: " + e.getMessage());
        }
    }

    @Override
    public FormatResponse handleHostedDelete(RepositoryConfig repo, String path, HttpServletRequest request) {
        if (!assetStore.delete(repo.id(), path)) {
            return new NotFoundResponse("Asset not found: " + path);
        }
        return new ContentResponse(InputStream.nullInputStream(), "application/json", 0, Map.of(), Map.of());
    }

    @Override
    public FormatResponse handleProxyGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        // Check local cache first
        Optional<AssetEntity> cachedAsset = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
        if (cachedAsset.isPresent() && cachedAsset.get().getBlobRef() != null) {
            AssetEntity asset = cachedAsset.get();
            boolean expired = proxyCacheChecker != null && proxyCacheChecker.isExpired(asset, repo);
            if (!expired) {
                FormatResponse cached = assetStore.serve(asset);
                if (!cached.isNotFound()) {
                    log.debug("Proxy cache hit for repo={} path={}", repo.name(), path);
                    RepositoryMetrics.countCacheHit();
                    return cached;
                }
                // The row outlived its blob. The upstream still has the artifact.
            }
            log.debug("Proxy cache expired or unreadable for repo={} path={}", repo.name(), path);
        }

        // Delegate to ProxyFetchService for remote fetch
        if (proxyFetchService != null) {
            Optional<FormatResponse> fetched = proxyFetchService.fetchAndCache(repo, path, coordinateExtractor);
            if (fetched.isPresent()) {
                return staleOr(repo, cachedAsset, fetched.get());
            }
            return new NotFoundResponse("Asset not found on remote: " + path);
        }

        // Fallback: if ProxyFetchService not available, just do local lookup
        return lookupAsset(repo, path);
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
            FormatResponse stale = assetStore.serve(cachedAsset.get());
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
        return lookupAsset(repo, path);
    }

    @Override
    public boolean isMetadataPath(String path) {
        return false;
    }

    @Override
    public Optional<FormatResponse> mergeMetadata(
            RepositoryConfig groupRepo, String path, List<FormatResponse> memberResponses) {
        return Optional.empty();
    }

    private FormatResponse lookupAsset(RepositoryConfig repo, String path) {
        return assetRepository.findByRepositoryIdAndPath(repo.id(), path)
                .map(assetStore::serve)
                .orElseGet(() -> new NotFoundResponse("Asset not found: " + path));
    }

    private String determineContentType(HttpServletRequest request, String path) {
        String requestContentType = request.getContentType();
        if (requestContentType != null && !requestContentType.isBlank()) {
            return requestContentType;
        }

        String guessed = URLConnection.guessContentTypeFromName(path);
        if (guessed != null) {
            return guessed;
        }

        return DEFAULT_CONTENT_TYPE;
    }
}
