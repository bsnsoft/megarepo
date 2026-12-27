package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.docker.DockerAssets.Origin;
import de.bsnsoft.megarepo.format.docker.DockerAssets.WrongDigestException;
import de.bsnsoft.megarepo.format.docker.DockerProxyClient.UpstreamRateLimitException;
import de.bsnsoft.megarepo.format.docker.DockerProxyClient.UpstreamResponse;
import de.bsnsoft.megarepo.repository.RepositoryMetrics;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.proxy.ProxyCacheChecker;
import de.bsnsoft.megarepo.repository.proxy.UpstreamPatience;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Brings manifests and layers of an upstream registry into the cache of a proxy repository.
 *
 * <p>Nothing gets there before its digest has been checked. What is addressed by digest never
 * changes and is fetched once. A tag can move, so it is checked again when its time in the
 * cache is over, with a HEAD request: Docker Hub counts every GET of a manifest as a pull,
 * and limits those.
 *
 * <p>If the upstream cannot answer (no connection, an error, too many requests, a refused
 * login), an outdated copy of a tag is better than none and is served.
 *
 * <p>The methods return an error, or nothing if the cache has what was asked for.
 */
@Component
public class DockerProxy {

    private static final Logger log = LoggerFactory.getLogger(DockerProxy.class);

    /** The size registries accept for a manifest, and more than enough for a page of tags. */
    static final int MAX_DOCUMENT_BYTES = 4 * 1024 * 1024;

    private static final Map<String, String> ACCEPT = Map.of("Accept", String.join(", ",
            "application/vnd.oci.image.index.v1+json",
            "application/vnd.docker.distribution.manifest.list.v2+json",
            "application/vnd.oci.image.manifest.v1+json",
            "application/vnd.docker.distribution.manifest.v2+json"));

    private static final Pattern NEXT_PAGE = Pattern.compile("<[^>?]*\\?([^>]*)>\\s*;.*rel=\"?next\"?.*");

    private final DockerProxyClient client;
    private final DockerAssets assets;
    private final AssetStore assetStore;
    private final AssetJpaRepository assetRepository;
    private final ProxyCacheChecker cacheChecker;

    /** What is being fetched right now. Whoever wants the same waits for it. */
    private final Map<String, CompletableFuture<Result>> running = new ConcurrentHashMap<>();

    /** @param gaveUp whether a group in a hurry stopped waiting. Others may have more time */
    private record Result(Optional<FormatResponse> response, boolean gaveUp) {}

    public DockerProxy(
            DockerProxyClient client,
            DockerAssets assets,
            AssetStore assetStore,
            AssetJpaRepository assetRepository,
            ProxyCacheChecker cacheChecker) {
        this.client = client;
        this.assets = assets;
        this.assetStore = assetStore;
        this.assetRepository = assetRepository;
        this.cacheChecker = cacheChecker;
    }

    // ---- Manifests ----

    /** @param reference a tag or a digest */
    Optional<FormatResponse> fetchManifest(RepositoryConfig repo, String image, String reference) {
        if (isCurrent(repo, cached(repo, image, reference), reference)) {
            RepositoryMetrics.countCacheHit();
            return Optional.empty();
        }
        return once(repo.id() + "|manifest|" + image + "|" + reference, () -> {
            Optional<AssetEntity> cached = cached(repo, image, reference);
            if (isCurrent(repo, cached, reference)) {
                return Optional.empty();
            }
            try {
                return refreshManifest(repo, image, reference, cached.orElse(null));
            } catch (IOException e) {
                if (cached.isPresent()) {
                    log.warn("Serving the cached {}:{} from '{}', although it may be outdated: {}",
                            image, reference, repo.name(), e.getMessage());
                    return Optional.empty();
                }
                log.warn("Failed to fetch {}:{} for '{}': {}", image, reference, repo.name(), e.getMessage());
                return Optional.of(unavailable(e));
            }
        });
    }

    private Optional<AssetEntity> cached(RepositoryConfig repo, String image, String reference) {
        return assetRepository
                .findByRepositoryIdAndPath(repo.id(), DockerAssets.manifestPath(image, reference))
                .filter(asset -> assetStore.hasContent(asset.getBlobRef()));
    }

    private boolean isCurrent(RepositoryConfig repo, Optional<AssetEntity> cached, String reference) {
        return cached.isPresent()
                && (DockerDigest.isValid(reference) || !cacheChecker.isMetadataExpired(cached.get(), repo));
    }

    /**
     * @param outdated the copy in the cache, {@code null} if there is none
     * @throws IOException if the upstream has no usable answer
     */
    private Optional<FormatResponse> refreshManifest(
            RepositoryConfig repo, String image, String reference, AssetEntity outdated) throws IOException {
        String upstreamImage = DockerUpstream.of(repo).imageName(image);
        String path = "/v2/" + upstreamImage + "/manifests/" + reference;

        if (outdated != null) {
            try (UpstreamResponse head = client.send("HEAD", repo, upstreamImage, path, ACCEPT)) {
                String digest = head.header("Docker-Content-Digest");
                if (head.status() == 404) {
                    return Optional.of(manifestUnknown(image, reference));
                }
                if (head.status() == 200 && DockerDigest.isValid(digest)) {
                    if (digest.equals(DockerDigest.PREFIX + outdated.getChecksumSha256())) {
                        assets.confirmed(outdated.getId());
                        return Optional.empty();
                    }
                    if (assets.tagManifest(repo, image, reference, digest, Origin.PROXY)) {
                        return Optional.empty();
                    }
                }
                if (head.status() == 429 || head.status() >= 500) {
                    requireSuccess(head, repo);
                }
                // Not every registry answers HEAD, and not every one names the digest. Then a GET it is.
            }
        }

        try (UpstreamResponse answer = client.send("GET", repo, upstreamImage, path, ACCEPT)) {
            if (isRefusal(answer.status()) && outdated == null) {
                return Optional.of(answer.status() == 404
                        ? manifestUnknown(image, reference)
                        : DockerErrors.error(404, "MANIFEST_UNKNOWN", noAccess(repo, image)));
            }
            requireSuccess(answer, repo);
            storeManifest(repo, image, reference, answer);
            return Optional.empty();
        }
    }

    private void storeManifest(RepositoryConfig repo, String image, String reference, UpstreamResponse answer)
            throws IOException {
        byte[] manifest = readDocument(answer);
        String digest = DockerDigest.of(manifest);
        String expected = DockerDigest.isValid(reference) ? reference : answer.header("Docker-Content-Digest");
        if (DockerDigest.isValid(expected) && !expected.equals(digest)) {
            throw new IOException("The upstream sent a manifest with the digest " + digest + " instead of " + expected);
        }
        // Without a digest to compare with, this is what catches the login page of a proxy.
        DockerManifestContent content = DockerManifestContent.parse(manifest);
        String contentType = answer.header("Content-Type");
        if (contentType == null || !contentType.contains("vnd.")) {
            contentType = content.mediaType().orElse(DockerRequestHandler.DEFAULT_MANIFEST_TYPE);
        }
        String tag = DockerDigest.isValid(reference) ? null : reference;
        assets.cacheManifest(repo, image, tag, digest, contentType, manifest);
        RepositoryMetrics.countCacheMiss();
        log.info("Docker proxy cached manifest: repo={} image={} ref={} digest={}", repo.name(), image, reference, digest);
    }

    // ---- Layers ----

    Optional<FormatResponse> fetchBlob(RepositoryConfig repo, String image, String digest) {
        if (hasBlob(repo, digest)) {
            RepositoryMetrics.countCacheHit();
            return Optional.empty();
        }
        return once(repo.id() + "|blob|" + digest, () -> {
            if (hasBlob(repo, digest)) {
                return Optional.empty();
            }
            try (UpstreamResponse answer = requestBlob("GET", repo, image, digest)) {
                if (isRefusal(answer.status())) {
                    return Optional.of(blobRefused(answer.status(), repo, image));
                }
                requireSuccess(answer, repo);
                storeBlob(repo, image, digest, answer);
                return Optional.empty();
            } catch (IOException e) {
                log.warn("Failed to fetch blob {} of {} for '{}': {}", digest, image, repo.name(), e.getMessage());
                return Optional.of(unavailable(e));
            }
        });
    }

    /** Answers a HEAD request without downloading the layer. */
    FormatResponse describeBlob(RepositoryConfig repo, String image, String digest, Map<String, String> headers) {
        try (UpstreamResponse answer = requestBlob("HEAD", repo, image, digest)) {
            if (isRefusal(answer.status())) {
                return blobRefused(answer.status(), repo, image);
            }
            requireSuccess(answer, repo);
            return new ContentResponse(
                    InputStream.nullInputStream(), "application/octet-stream", answer.contentLength(), headers, Map.of());
        } catch (IOException e) {
            log.warn("Failed to look up blob {} of {} for '{}': {}", digest, image, repo.name(), e.getMessage());
            return unavailable(e);
        }
    }

    boolean hasBlob(RepositoryConfig repo, String digest) {
        return DockerDigest.hex(digest).stream()
                .flatMap(checksum -> assetRepository.findByRepositoryIdAndChecksumSha256(repo.id(), checksum).stream())
                .anyMatch(asset -> asset.getPath().contains("/blobs/") && assetStore.hasContent(asset.getBlobRef()));
    }

    private UpstreamResponse requestBlob(String method, RepositoryConfig repo, String image, String digest)
            throws IOException {
        String upstreamImage = DockerUpstream.of(repo).imageName(image);
        return client.send(method, repo, upstreamImage, "/v2/" + upstreamImage + "/blobs/" + digest, Map.of());
    }

    private void storeBlob(RepositoryConfig repo, String image, String digest, UpstreamResponse answer)
            throws IOException {
        var transfer = new Transfer(answer.body());
        try {
            long size = assets.storeBlob(repo, image, digest, transfer, Origin.PROXY);
            RepositoryMetrics.countCacheMiss();
            log.info("Docker proxy cached blob: repo={} image={} digest={} size={}",
                    repo.name(), image, digest, size);
        } catch (WrongDigestException e) {
            throw new IOException("The upstream sent " + e.size() + " bytes with the digest " + e.actual()
                    + " instead of " + digest);
        } catch (RuntimeException e) {
            // The blob stores wrap what goes wrong while they copy
            if (transfer.failure != null) {
                throw new IOException("The transfer broke off after %d of %d bytes: %s".formatted(
                        transfer.received, answer.contentLength(), transfer.failure.getMessage()), transfer.failure);
            }
            throw e;
        }
    }

    /** Remembers whether it was the upstream that broke off, or something went wrong here. */
    private static final class Transfer implements BlobContent {

        private final InputStream upstream;
        private long received;
        private IOException failure;

        Transfer(InputStream upstream) {
            this.upstream = upstream;
        }

        @Override
        public void writeTo(OutputStream out) throws IOException {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = read(buffer)) != -1) {
                out.write(buffer, 0, count);
                received += count;
            }
        }

        private int read(byte[] buffer) throws IOException {
            try {
                return upstream.read(buffer);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }
    }

    // ---- Tags ----

    /**
     * The tags the upstream lists.
     *
     * @param query  the query string of the client, which can ask for a single page
     * @param self   the path of this list at MegaRepo, for the link to the next page
     * @param cached the tags in the cache, in case the upstream has no answer
     */
    FormatResponse listTags(
            RepositoryConfig repo, String image, String query, String self, Supplier<Optional<FormatResponse>> cached) {
        String upstreamImage = DockerUpstream.of(repo).imageName(image);
        String path = "/v2/" + upstreamImage + "/tags/list" + (query == null ? "" : "?" + query);
        try (UpstreamResponse answer = client.send("GET", repo, upstreamImage, path, Map.of())) {
            if (isRefusal(answer.status())) {
                return DockerErrors.error(404, "NAME_UNKNOWN",
                        answer.status() == 404 ? "repository name not known to registry" : noAccess(repo, image));
            }
            requireSuccess(answer, repo);
            byte[] body = readDocument(answer);

            Map<String, String> headers = new HashMap<>(DockerErrors.VERSION_HEADER);
            Matcher next = NEXT_PAGE.matcher(String.valueOf(answer.header("Link")));
            if (next.matches()) {
                headers.put("Link", "<" + self + "?" + next.group(1) + ">; rel=\"next\"");
            }
            return new ContentResponse(
                    new ByteArrayInputStream(body), "application/json", body.length, headers, Map.of());
        } catch (IOException e) {
            log.warn("Failed to list the tags of {} for '{}': {}", image, repo.name(), e.getMessage());
            return cached.get().orElseGet(() -> unavailable(e));
        }
    }

    // ---- Answers of the upstream ----

    /** "Not here" and "not for you". Docker Hub answers 401 for images that do not exist. */
    private static boolean isRefusal(int status) {
        return status == 401 || status == 403 || status == 404;
    }

    private static void requireSuccess(UpstreamResponse answer, RepositoryConfig repo) throws IOException {
        if (answer.status() == 429) {
            throw new UpstreamRateLimitException(
                    DockerUpstream.of(repo).uri().getHost(), answer.header("Retry-After"));
        }
        if (answer.status() != 200) {
            throw new IOException("The upstream answered with status " + answer.status());
        }
    }

    private static byte[] readDocument(UpstreamResponse answer) throws IOException {
        byte[] document = answer.body().readNBytes(MAX_DOCUMENT_BYTES + 1);
        if (document.length > MAX_DOCUMENT_BYTES) {
            throw new IOException("The upstream sent more than " + MAX_DOCUMENT_BYTES + " bytes");
        }
        return document;
    }

    private static FormatResponse unavailable(IOException cause) {
        if (cause instanceof UpstreamRateLimitException limit) {
            return DockerErrors.error(429, "TOOMANYREQUESTS", limit.getMessage(),
                    limit.retryAfter() == null ? Map.of() : Map.of("Retry-After", limit.retryAfter()));
        }
        return DockerErrors.error(502, "UNAVAILABLE", "Failed to fetch from upstream: " + cause.getMessage());
    }

    private static FormatResponse manifestUnknown(String image, String reference) {
        return DockerErrors.error(404, "MANIFEST_UNKNOWN", "manifest unknown: " + image + ":" + reference);
    }

    private static FormatResponse blobRefused(int status, RepositoryConfig repo, String image) {
        return DockerErrors.error(404, "BLOB_UNKNOWN",
                status == 404 ? "blob unknown to registry" : noAccess(repo, image));
    }

    private static String noAccess(RepositoryConfig repo, String image) {
        return "The upstream of '" + repo.displayName() + "' denies access to " + image
                + ": it does not exist there, or it needs other credentials";
    }

    /** Runs a fetch, unless the same one is running already; then waits for its result. */
    private Optional<FormatResponse> once(String key, Supplier<Optional<FormatResponse>> fetch) {
        var mine = new CompletableFuture<Result>();
        var other = running.putIfAbsent(key, mine);
        if (other != null) {
            Result result;
            try {
                result = other.join();
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
            if (!result.gaveUp()) {
                return result.response();
            }
            if (UpstreamPatience.limit().isPresent()) {
                UpstreamPatience.runOut();
                return result.response();
            }
            running.remove(key, other);
            return once(key, fetch);
        }
        try {
            Optional<FormatResponse> result = fetch.get();
            mine.complete(new Result(result, UpstreamPatience.hasRunOut() && result.isPresent()));
            return result;
        } catch (RuntimeException | Error e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            running.remove(key, mine);
        }
    }
}
