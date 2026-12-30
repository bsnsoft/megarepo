package de.bsnsoft.megarepo.format.maven;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.maven.checksum.ChecksumFileHandler;
import de.bsnsoft.megarepo.format.maven.metadata.HostedMetadata;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataGenerator;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataMerger;
import de.bsnsoft.megarepo.format.maven.metadata.MavenMetadataModel;
import de.bsnsoft.megarepo.format.maven.policy.LayoutValidator;
import de.bsnsoft.megarepo.format.maven.policy.ValidationException;
import de.bsnsoft.megarepo.format.maven.policy.VersionPolicyEnforcer;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.assets.ReplaceRule;
import de.bsnsoft.megarepo.repository.assets.WritePolicyGuard;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.ProxyFetchService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class MavenRequestHandler implements FormatRequestHandler {

    private static final Logger log = LoggerFactory.getLogger(MavenRequestHandler.class);
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private final AssetJpaRepository assetRepository;
    private final AssetStore assetStore;
    private final MavenCoordinateExtractor coordinateExtractor;
    private final ChecksumFileHandler checksumFileHandler;
    private final VersionPolicyEnforcer versionPolicyEnforcer;
    private final LayoutValidator layoutValidator;
    private final MavenMetadataMerger metadataMerger;
    private final MavenMetadataGenerator metadataGenerator;
    private final HostedMetadata hostedMetadata;

    @Autowired(required = false)
    private ProxyFetchService proxyFetchService;

    @Autowired(required = false)
    private ProxyCacheChecker proxyCacheChecker;

    public MavenRequestHandler(
            AssetJpaRepository assetRepository,
            AssetStore assetStore,
            MavenCoordinateExtractor coordinateExtractor,
            ChecksumFileHandler checksumFileHandler,
            VersionPolicyEnforcer versionPolicyEnforcer,
            LayoutValidator layoutValidator,
            MavenMetadataMerger metadataMerger,
            MavenMetadataGenerator metadataGenerator,
            HostedMetadata hostedMetadata) {
        this.assetRepository = assetRepository;
        this.assetStore = assetStore;
        this.coordinateExtractor = coordinateExtractor;
        this.checksumFileHandler = checksumFileHandler;
        this.versionPolicyEnforcer = versionPolicyEnforcer;
        this.layoutValidator = layoutValidator;
        this.metadataMerger = metadataMerger;
        this.metadataGenerator = metadataGenerator;
        this.hostedMetadata = hostedMetadata;
    }

    @Override
    public FormatResponse handleHostedGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        // Check if path is a checksum request (.md5, .sha1, .sha256, .sha512)
        if (checksumFileHandler.isChecksumPath(path)) {
            String original = checksumFileHandler.originalPath(path);
            return isMetadataPath(original)
                    ? checksumFileHandler.checksumOf(currentMetadata(repo, original), path)
                    : checksumFileHandler.handleChecksumRequest(repo.id(), path);
        }
        return isMetadataPath(path) ? currentMetadata(repo, path) : lookupAsset(repo, path);
    }

    private FormatResponse currentMetadata(RepositoryConfig repo, String path) {
        FormatResponse stored = lookupAsset(repo, path);
        return stored instanceof ContentResponse content
                ? hostedMetadata.current(repo.id(), path, content)
                : stored;
    }

    @Override
    public FormatResponse handleHostedPut(RepositoryConfig repo, String path, HttpServletRequest request) {
        // Checksums are computed here; an uploaded one is accepted and never stored
        if (checksumFileHandler.isChecksumPath(path)) {
            return WritePolicyGuard.refuseWrite(repo).orElseGet(() -> new CreatedResponse(path, Map.of()));
        }
        try {
            return assetStore.store(uploadOf(
                    repo,
                    path,
                    determineContentType(request, path),
                    BlobContent.of(request.getInputStream()),
                    request.getRemoteUser(),
                    request.getRemoteAddr()));
        } catch (ValidationException e) {
            return new ErrorResponse(400, e.getMessage());
        } catch (IOException e) {
            return new ErrorResponse(500, "Failed to read upload: " + e.getMessage());
        }
    }

    /**
     * What has to be stored for a file at the given repository path, after full Maven validation
     * (layout policy, coordinate extraction, version policy). For {@code mvn deploy} and for the
     * manual upload ({@link MavenUploadHandler}).
     *
     * @throws ValidationException if the file must not be there
     */
    AssetUpload uploadOf(
            RepositoryConfig repo,
            String path,
            String contentType,
            BlobContent content,
            String username,
            String clientIp) {
        AssetUpload upload = new AssetUpload(repo, username, clientIp).file(path, contentType, content);

        // Metadata is written again with every deployment. It belongs to no version, so there is
        // nothing to validate.
        if (isMetadataPath(path)) {
            return upload.replace(ReplaceRule.ALWAYS);
        }

        layoutValidator.validatePath(repo, path);
        ComponentCoordinates coords = coordinateExtractor.extractFromPath(path)
                .orElseThrow(() -> new ValidationException("Cannot extract Maven coordinates from path: " + path));
        versionPolicyEnforcer.enforceVersionPolicy(repo, coords.version());

        if (versionPolicyEnforcer.isSnapshotVersion(coords.version())) {
            upload.replace(ReplaceRule.ALWAYS);
        }
        return upload.component(coords);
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
        if (checksumFileHandler.isChecksumPath(path)) {
            return checksumFileHandler.handleChecksumRequest(repo.id(), path);
        }

        // Check local cache
        Optional<AssetEntity> cachedAsset = assetRepository.findByRepositoryIdAndPath(repo.id(), path);
        if (cachedAsset.isPresent() && cachedAsset.get().getBlobRef() != null) {
            AssetEntity asset = cachedAsset.get();
            boolean expired;
            if (isMetadataPath(path)) {
                // Metadata: use shorter metadataMaxAge TTL
                expired = proxyCacheChecker != null && proxyCacheChecker.isMetadataExpired(asset, repo);
            } else {
                expired = proxyCacheChecker != null && proxyCacheChecker.isExpired(asset, repo);
            }
            if (!expired) {
                FormatResponse cached = assetStore.serve(asset);
                if (!cached.isNotFound()) {
                    log.debug("Maven proxy cache hit for repo={} path={}", repo.name(), path);
                    RepositoryMetrics.countCacheHit();
                    return cached;
                }
                // The row outlived its blob. The upstream still has the artifact.
            }
            log.debug("Maven proxy cache expired or unreadable for repo={} path={}", repo.name(), path);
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
        if (checksumFileHandler.isChecksumPath(path)) {
            return checksumFileHandler.handleChecksumRequest(repo.id(), path);
        }
        return lookupAsset(repo, path);
    }

    @Override
    public boolean isMetadataPath(String path) {
        if (path == null) {
            return false;
        }
        String filename = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
        return filename.equals("maven-metadata.xml");
    }

    @Override
    public Optional<FormatResponse> mergeMetadata(
            RepositoryConfig groupRepo, String path, List<FormatResponse> memberResponses) {
        List<byte[]> answers = new ArrayList<>();
        for (FormatResponse response : memberResponses) {
            if (response instanceof ContentResponse content) {
                try (InputStream member = content.content()) {
                    answers.add(member.readAllBytes());
                } catch (IOException e) {
                    log.warn("Failed to read metadata from member response: {}", e.getMessage());
                }
            }
        }
        if (answers.isEmpty()) {
            return Optional.empty();
        }
        // As it is if there is only one: what is not known here would get lost in the merging.
        byte[] result = answers.size() == 1 ? answers.getFirst() : merge(answers);
        return Optional.of(new ContentResponse(new ByteArrayInputStream(result), "application/xml", result.length,
                Map.of(), HostedMetadata.checksums(result)));
    }

    private byte[] merge(List<byte[]> answers) {
        List<MavenMetadataModel> models = new ArrayList<>();
        for (byte[] answer : answers) {
            try {
                models.add(metadataGenerator.parseFromXml(new String(answer, StandardCharsets.UTF_8)));
            } catch (IllegalArgumentException e) {
                log.warn("Failed to parse metadata from member response: {}", e.getMessage());
            }
        }
        return models.isEmpty()
                ? answers.getFirst()
                : metadataGenerator.serializeToXml(metadataMerger.mergeMetadata(models)).getBytes(StandardCharsets.UTF_8);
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

        if (path.endsWith(".pom") || path.endsWith(".xml")) {
            return "application/xml";
        }
        if (path.endsWith(".jar")) {
            return "application/java-archive";
        }

        return DEFAULT_CONTENT_TYPE;
    }
}
