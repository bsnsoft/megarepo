package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.EmptyResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.WritePolicy;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.docker.DockerAssets.TagExistsException;
import de.bsnsoft.megarepo.format.docker.DockerAssets.WrongDigestException;
import de.bsnsoft.megarepo.format.docker.model.DockerManifestList;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.WritePolicyGuard;
import de.bsnsoft.megarepo.security.auth.AccessTokens;
import de.bsnsoft.megarepo.security.auth.DockerTokenChallenge;
import de.bsnsoft.megarepo.security.auth.GuestAuthenticationToken;
import de.bsnsoft.megarepo.security.auth.JwtTokenProvider;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Handles Docker Registry V2 API requests.
 *
 * <p>The Docker registry protocol uses a different path structure than typical artifact repositories.
 * All paths are under {@code v2/} and use the following patterns:
 * <ul>
 *   <li>{@code v2/} - API version check</li>
 *   <li>{@code v2/_catalog} - list repositories</li>
 *   <li>{@code v2/{name}/tags/list} - list tags for an image</li>
 *   <li>{@code v2/{name}/manifests/{reference}} - pull/push manifest</li>
 *   <li>{@code v2/{name}/blobs/{digest}} - pull blob (layer/config)</li>
 *   <li>{@code v2/{name}/blobs/uploads/} - initiate blob upload</li>
 *   <li>{@code v2/{name}/blobs/uploads/{uuid}} - chunked upload / complete upload</li>
 * </ul>
 */
@Component
public class DockerRequestHandler implements FormatRequestHandler {

    private static final Logger log = LoggerFactory.getLogger(DockerRequestHandler.class);
    private static final String FORMAT = "docker";
    private static final AuthenticationTrustResolver TRUST_RESOLVER = new AuthenticationTrustResolverImpl();

    // Path patterns for Docker V2 API (paths arrive without leading slash)
    private static final Pattern V2_BASE = Pattern.compile("^v2/?$");
    private static final Pattern V2_TOKEN = Pattern.compile("^v2/token$");
    private static final Pattern V2_CATALOG = Pattern.compile("^v2/_catalog$");
    private static final Pattern V2_TAGS_LIST = Pattern.compile("^v2/(.+)/tags/list$");
    private static final Pattern V2_MANIFESTS = Pattern.compile("^v2/(.+)/manifests/(.+)$");
    private static final Pattern V2_BLOBS = Pattern.compile("^v2/(.+)/blobs/(sha256:.+)$");
    private static final Pattern V2_BLOB_UPLOAD_INIT = Pattern.compile("^v2/(.+)/blobs/uploads/?$");
    private static final Pattern V2_BLOB_UPLOAD = Pattern.compile("^v2/(.+)/blobs/uploads/([a-f0-9\\-]+)$");

    private static final Pattern REFERRERS_TAG = Pattern.compile("^v2/(.+)/manifests/sha256-[0-9a-f]{64}$");

    private static final Pattern CONTENT_RANGE = Pattern.compile("(?:bytes[ =])?(\\d{1,18})-\\d{1,18}(?:/.*)?");

    /** The first type of manifests, which registries have stopped to take long ago. */
    private static final String SCHEMA_1 = "application/vnd.docker.distribution.manifest.v1+json";

    static final String DEFAULT_MANIFEST_TYPE = "application/vnd.docker.distribution.manifest.v2+json";
    private static final String BLOB_TYPE = "application/octet-stream";

    private final AssetJpaRepository assetRepository;
    private final DockerAssets assets;
    private final DockerUploads uploads;
    private final DockerProxy proxy;
    private final AssetStore assetStore;
    private final ObjectMapper objectMapper;
    private final JwtTokenProvider jwtTokenProvider;
    private final AccessTokens accessTokens;
    private final AuthenticationProvider authenticationProvider;
    private final DownloadTracker downloadTracker;
    private final DockerGroup group;

    public DockerRequestHandler(
            AssetJpaRepository assetRepository,
            DockerAssets assets,
            DockerUploads uploads,
            DockerProxy proxy,
            AssetStore assetStore,
            JwtTokenProvider jwtTokenProvider,
            AccessTokens accessTokens,
            AuthenticationProvider authenticationProvider,
            DownloadTracker downloadTracker,
            DockerGroup group) {
        this.assetRepository = assetRepository;
        this.assets = assets;
        this.uploads = uploads;
        this.proxy = proxy;
        this.assetStore = assetStore;
        this.jwtTokenProvider = jwtTokenProvider;
        this.accessTokens = accessTokens;
        this.authenticationProvider = authenticationProvider;
        this.downloadTracker = downloadTracker;
        this.group = group;
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public FormatResponse handleHostedGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        log.debug("Docker GET: repo={} path={} method={}", repo.name(), path, request.getMethod());

        // HEAD requests also route through handleHostedGet in the framework
        boolean isHead = "HEAD".equalsIgnoreCase(request.getMethod());

        // GET /v2/token - Docker token authentication endpoint
        if (V2_TOKEN.matcher(path).matches()) {
            return handleTokenRequest(repo, request);
        }

        // GET /v2/ - API version check (returns 401 challenge if unauthenticated)
        if (V2_BASE.matcher(path).matches()) {
            return apiVersionCheck(repo, request);
        }

        // GET /v2/_catalog - list repositories
        Matcher catalogMatcher = V2_CATALOG.matcher(path);
        if (catalogMatcher.matches()) {
            return listRepositories(repo, request);
        }

        // GET /v2/{name}/tags/list
        Matcher tagsMatcher = V2_TAGS_LIST.matcher(path);
        if (tagsMatcher.matches()) {
            String imageName = tagsMatcher.group(1);
            return listTags(repo, imageName, request)
                    .orElseGet(() -> DockerErrors.error(404, "NAME_UNKNOWN", "repository name not known to registry"));
        }

        // GET/HEAD /v2/{name}/manifests/{reference}
        Matcher manifestMatcher = V2_MANIFESTS.matcher(path);
        if (manifestMatcher.matches()) {
            String imageName = manifestMatcher.group(1);
            String reference = manifestMatcher.group(2);
            return getManifest(repo, imageName, reference);
        }

        // GET/HEAD /v2/{name}/blobs/{digest}
        Matcher blobMatcher = V2_BLOBS.matcher(path);
        if (blobMatcher.matches()) {
            String imageName = blobMatcher.group(1);
            String digest = blobMatcher.group(2);
            return isHead ? headBlob(repo, imageName, digest) : getBlob(repo, imageName, digest);
        }

        // GET /v2/{name}/blobs/uploads/{uuid} - how much of an upload has arrived
        Matcher uploadMatcher = V2_BLOB_UPLOAD.matcher(path);
        if (uploadMatcher.matches()) {
            return uploads.find(uploadMatcher.group(2), repo.id(), uploadMatcher.group(1))
                    .<FormatResponse>map(upload -> new EmptyResponse(
                            204, uploadHeaders(repo, uploadMatcher.group(1), upload, request)))
                    .orElseGet(DockerRequestHandler::uploadUnknown);
        }

        return new NotFoundResponse("Unknown Docker registry endpoint: " + path);
    }

    @Override
    public FormatResponse handleHostedPut(RepositoryConfig repo, String path, HttpServletRequest request) {
        log.debug("Docker PUT: repo={} path={}", repo.name(), path);

        if (repo.writePolicy() == WritePolicy.DENY) {
            return writeRefused(400, "Repository is read only: " + repo.displayName());
        }

        // PUT /v2/{name}/manifests/{reference} - push manifest
        Matcher manifestMatcher = V2_MANIFESTS.matcher(path);
        if (manifestMatcher.matches()) {
            String imageName = manifestMatcher.group(1);
            String reference = manifestMatcher.group(2);
            return putManifest(repo, imageName, reference, request);
        }

        // PUT /v2/{name}/blobs/uploads/{uuid}?digest=sha256:... - complete blob upload
        Matcher uploadMatcher = V2_BLOB_UPLOAD.matcher(path);
        if (uploadMatcher.matches()) {
            String imageName = uploadMatcher.group(1);
            String uploadUuid = uploadMatcher.group(2);
            String digest = queryParameter(request, "digest");
            if (digest != null) {
                return completeBlobUpload(repo, imageName, uploadUuid, digest, request);
            }
            // PUT without digest: chunked upload continuation
            return uploadBlobChunk(repo, imageName, uploadUuid, request);
        }

        // POST /v2/{name}/blobs/uploads/ - initiate blob upload
        // Note: POST requests may be routed to PUT handler depending on framework config
        Matcher uploadInitMatcher = V2_BLOB_UPLOAD_INIT.matcher(path);
        if (uploadInitMatcher.matches()) {
            String imageName = uploadInitMatcher.group(1);
            return initiateBlobUpload(repo, imageName, request);
        }

        return new ErrorResponse(405, "Method not allowed for path: " + path);
    }

    @Override
    public FormatResponse handleHostedDelete(RepositoryConfig repo, String path, HttpServletRequest request) {
        // DELETE /v2/{name}/manifests/{reference}
        Matcher manifestMatcher = V2_MANIFESTS.matcher(path);
        if (manifestMatcher.matches()) {
            String imageName = manifestMatcher.group(1);
            String reference = manifestMatcher.group(2);
            return deleted(assets.deleteManifest(repo.id(), imageName, reference), "MANIFEST_UNKNOWN", "manifest unknown");
        }

        // DELETE /v2/{name}/blobs/{digest}
        Matcher blobMatcher = V2_BLOBS.matcher(path);
        if (blobMatcher.matches()) {
            String digest = blobMatcher.group(2);
            return deleted(assets.deleteBlob(repo.id(), blobMatcher.group(1), digest), "BLOB_UNKNOWN", "blob unknown to registry");
        }

        // DELETE /v2/{name}/blobs/uploads/{uuid} - give up an upload
        Matcher uploadMatcher = V2_BLOB_UPLOAD.matcher(path);
        if (uploadMatcher.matches()) {
            var upload = uploads.find(uploadMatcher.group(2), repo.id(), uploadMatcher.group(1));
            upload.ifPresent(uploads::discard);
            return upload.isPresent() ? new EmptyResponse(204, DockerErrors.VERSION_HEADER) : uploadUnknown();
        }

        return new ErrorResponse(405, "Method not allowed for path: " + path);
    }

    @Override
    public FormatResponse handleProxyGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        log.debug("Docker PROXY GET: repo={} path={}", repo.name(), path);

        boolean isHead = "HEAD".equalsIgnoreCase(request.getMethod());

        // GET /v2/token — proxy repos handle tokens locally (clients auth against MegaRepo, not upstream)
        if (V2_TOKEN.matcher(path).matches()) {
            return handleTokenRequest(repo, request);
        }

        // GET /v2/ — API version check (handled locally)
        if (V2_BASE.matcher(path).matches()) {
            return apiVersionCheck(repo, request);
        }

        // GET /v2/_catalog — list locally cached images
        if (V2_CATALOG.matcher(path).matches()) {
            return listRepositories(repo, request);
        }

        // GET /v2/{name}/tags/list — proxy to upstream for tag listing
        Matcher tagsMatcher = V2_TAGS_LIST.matcher(path);
        if (tagsMatcher.matches()) {
            String imageName = tagsMatcher.group(1);
            return proxy.listTags(repo, imageName, request.getQueryString(), address(repo.name(), request, tagsPath(imageName)),
                    () -> listTags(repo, imageName, request));
        }

        // GET/HEAD /v2/{name}/manifests/{reference}
        Matcher manifestMatcher = V2_MANIFESTS.matcher(path);
        if (manifestMatcher.matches()) {
            String imageName = manifestMatcher.group(1);
            String reference = manifestMatcher.group(2);
            FormatResponse manifest = proxy.fetchManifest(repo, imageName, reference)
                    .orElseGet(() -> getManifest(repo, imageName, reference));
            return manifest.isServerError() && isDispensable(path)
                    ? DockerErrors.error(404, "MANIFEST_UNKNOWN", "manifest unknown")
                    : manifest;
        }

        // GET/HEAD /v2/{name}/blobs/{digest}
        Matcher blobMatcher = V2_BLOBS.matcher(path);
        if (blobMatcher.matches()) {
            String imageName = blobMatcher.group(1);
            String digest = blobMatcher.group(2);
            if (isHead) {
                return proxy.hasBlob(repo, digest)
                        ? headBlob(repo, imageName, digest)
                        : proxy.describeBlob(repo, imageName, digest, blobHeaders(digest));
            }
            return proxy.fetchBlob(repo, imageName, digest).orElseGet(() -> getBlob(repo, imageName, digest));
        }

        return new NotFoundResponse("Unknown Docker registry endpoint: " + path);
    }

    /** Only the login. Everything else is asked of the members, see {@code GroupHandler}. */
    @Override
    public FormatResponse handleGroupGet(RepositoryConfig repo, String path, HttpServletRequest request) {
        return V2_TOKEN.matcher(path).matches() ? handleTokenRequest(repo, request) : apiVersionCheck(repo, request);
    }

    @Override
    public boolean isAnsweredByGroup(String path) {
        return V2_BASE.matcher(path).matches() || V2_TOKEN.matcher(path).matches();
    }

    @Override
    public boolean isMetadataPath(String path) {
        return V2_CATALOG.matcher(path).matches() || V2_TAGS_LIST.matcher(path).matches();
    }

    @Override
    public Optional<FormatResponse> mergeMetadata(
            RepositoryConfig groupRepo, String path, List<FormatResponse> memberResponses) {
        // The members have checked it, so it is a number or missing.
        Integer limit = currentRequest() instanceof HttpServletRequest current
                        && queryParameter(current, "n") instanceof String requested
                        && requested.matches("\\d{1,9}")
                ? Integer.valueOf(requested)
                : null;
        return group.merge(
                memberResponses,
                V2_CATALOG.matcher(path).matches() ? "repositories" : "tags",
                limit,
                address(groupRepo.name(), currentRequest(), path));
    }

    /**
     * Before it pushes, a client looks for every layer and for the manifest.
     *
     * <p>A pull can begin with a HEAD for the manifest as well, and nothing in the protocol tells the
     * two apart. This goes by what the clients accept; it is recorded from them, and
     * {@code DockerGroupTest} has the list. Before a push,
     * <ul>
     *   <li>Docker, containerd and BuildKit accept the one type they are about to send, and anything
     *       ({@code *}{@code /*}),
     *   <li>Helm asks for a digest and lists all types, without "anything",
     *   <li>crane, and presumably everything else that is built on go-containerregistry, lists all types,
     *       for a tag as well, and even those of 2015, which nobody else does with a HEAD,
     *   <li>Docker with its older image store, Podman, Buildah and Skopeo do not ask for the manifest.
     * </ul>
     * A pull with Docker or containerd begins with a HEAD for the four types of today. All others pull
     * with a GET. A client that is taken for the wrong one notices it only while a proxy cannot reach its
     * upstream: a push fails with 502, or a pull that would have failed with that is told 404.
     */
    @Override
    public boolean asksBeforeUpload(String path, HttpServletRequest request) {
        if (!"HEAD".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        if (V2_BLOBS.matcher(path).matches()) {
            return true;
        }
        Matcher manifest = V2_MANIFESTS.matcher(path);
        if (!manifest.matches()) {
            return false;
        }
        Set<String> accepted = Collections.list(request.getHeaders("Accept")).stream()
                .flatMap(header -> Arrays.stream(header.split(",")))
                .map(type -> type.split(";", 2)[0].trim())
                .collect(Collectors.toSet());
        boolean anything = accepted.remove("*/*");
        return accepted.size() <= 1
                || accepted.contains(SCHEMA_1)
                || DockerDigest.isValid(manifest.group(2)) && !anything;
    }

    /**
     * What is attached to an image, such as signatures, under the name it has in registries without
     * the referrers API: {@code sha256-<digest>}. Docker 29 looks for it after every manifest it
     * pulls. It is content with a 404, but gives the pull up with any other error. So an image that
     * MegaRepo has could not be pulled while Docker Hub was down.
     */
    @Override
    public boolean isDispensable(String path) {
        return REFERRERS_TAG.matcher(path).matches();
    }

    /** The login and the list of images are answered from here, whatever a rule says. */
    @Override
    public String routingPath(String path) {
        return isAnsweredByGroup(path) || V2_CATALOG.matcher(path).matches() ? null : path;
    }

    /** In the format of the protocol; clients show the message and decide by the code. */
    @Override
    public FormatResponse refusal(String path, FormatResponse general) {
        int status = general.errorStatus();
        String message = switch (general) {
            case NotFoundResponse refusal -> refusal.message();
            case ErrorResponse refusal -> refusal.message();
            case ErrorResponseWithHeaders refusal -> refusal.message();
            default -> "";
        };
        String code = switch (status) {
            case 403 -> "DENIED";
            case 404 -> V2_BLOBS.matcher(path).matches() ? "BLOB_UNKNOWN"
                    : V2_MANIFESTS.matcher(path).matches() ? "MANIFEST_UNKNOWN" : "NAME_UNKNOWN";
            case 405 -> "UNSUPPORTED";
            default -> "UNAVAILABLE";
        };
        return DockerErrors.error(status, code, message);
    }

    // ---- Docker V2 API endpoint implementations ----

    /**
     * Handles {@code GET /v2/} — the Docker API version check.
     *
     * <p>Returns 200 OK to an account (JWT Bearer or Basic auth). Everybody else gets a 401
     * that points the Docker CLI to our token endpoint, where it exchanges its credentials for
     * a Bearer token.
     *
     * <p>That includes the guest, although it may pull: a client that is let through here never
     * sends the credentials it has, so {@code docker push} would arrive as the guest as well. A
     * client without credentials gets a guest token and is let through with that.
     */
    private FormatResponse apiVersionCheck(RepositoryConfig repo, HttpServletRequest request) {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        boolean guestWithToken = caller instanceof GuestAuthenticationToken && presentsValidToken(request);

        if (!TRUST_RESOLVER.isAuthenticated(caller) && !guestWithToken) {
            return new ErrorResponseWithHeaders(
                    401, "UNAUTHORIZED", DockerTokenChallenge.headers(request, repo.name()), DockerTokenChallenge.BODY);
        }

        String body = "{}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = Map.of(
                "Docker-Distribution-API-Version", "registry/2.0");
        return new ContentResponse(
                new ByteArrayInputStream(bytes), "application/json", bytes.length, headers, Map.of());
    }

    private boolean presentsValidToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null
                && header.startsWith("Bearer ")
                && jwtTokenProvider.validateToken(header.substring("Bearer ".length()));
    }

    /**
     * Handles {@code GET /v2/token} — the Docker token authentication endpoint.
     *
     * <p>Docker CLI sends Basic auth credentials (from {@code docker login}) to this endpoint.
     * We verify the credentials and return a JWT Bearer token that the CLI will use for
     * subsequent registry requests. Without credentials the guest gets a guest token, which
     * is good for pulling only.
     */
    private FormatResponse handleTokenRequest(RepositoryConfig repo, HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");

        // Try to authenticate via Basic auth header
        if (authHeader != null && authHeader.startsWith("Basic ")) {
            try {
                String decoded = new String(
                        Base64.getDecoder().decode(authHeader.substring(6)), StandardCharsets.UTF_8);
                int colon = decoded.indexOf(':');
                if (colon > 0) {
                    String username = decoded.substring(0, colon);
                    String password = decoded.substring(colon + 1);

                    var authToken = new UsernamePasswordAuthenticationToken(username, password);
                    Authentication authenticated = authenticationProvider.authenticate(authToken);

                    if (authenticated.isAuthenticated()
                            && !GuestAuthenticationToken.isGuestName(authenticated.getName())) {
                        return accountToken(authenticated);
                    }
                }
            } catch (AuthenticationException e) {
                // Not the guest token instead: "docker login" would report success.
                log.debug("Docker token auth failed: {}", e.getMessage());
                return tokenDenied();
            } catch (IllegalArgumentException e) {
                log.debug("Invalid Basic auth header for Docker token endpoint");
            }
        }

        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller instanceof GuestAuthenticationToken) {
            return tokenResponse(jwtTokenProvider.generateGuestToken(caller.getName()));
        }

        // Already authenticated via JWT/session — issue a token for the current user
        if (TRUST_RESOLVER.isAuthenticated(caller)) {
            return accountToken(caller);
        }

        return tokenDenied();
    }

    private FormatResponse accountToken(Authentication account) {
        return accessTokens
                .issueFor(account)
                .map(DockerRequestHandler::tokenResponse)
                .orElseGet(DockerRequestHandler::tokenDenied);
    }

    private static FormatResponse tokenResponse(String token) {
        String body = "{\"token\":\"%s\",\"access_token\":\"%s\",\"expires_in\":3600}".formatted(token, token);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new ContentResponse(
                new ByteArrayInputStream(bytes), "application/json", bytes.length, Map.of(), Map.of());
    }

    private static FormatResponse tokenDenied() {
        return new ErrorResponseWithHeaders(
                401,
                "UNAUTHORIZED",
                Map.of(
                        "WWW-Authenticate", "Basic realm=\"MegaRepo\"",
                        "Docker-Distribution-API-Version", "registry/2.0"),
                DockerTokenChallenge.BODY);
    }

    private FormatResponse listRepositories(RepositoryConfig repo, HttpServletRequest request) {
        return listNames(
                request,
                address(repo.name(), request, "v2/_catalog"),
                "repositories",
                Map.of(),
                (limit, after) -> assets.images(repo.id(), limit, after));
    }

    /** @return empty if there is no such image */
    private Optional<FormatResponse> listTags(RepositoryConfig repo, String imageName, HttpServletRequest request) {
        if (!assets.hasImage(repo.id(), imageName)) {
            return Optional.empty();
        }
        return Optional.of(listNames(
                request,
                address(repo.name(), request, tagsPath(imageName)),
                "tags",
                Map.of("name", imageName),
                (limit, after) -> assets.tags(repo.id(), imageName, limit, after)));
    }

    private static String tagsPath(String imageName) {
        return "v2/" + imageName + "/tags/list";
    }

    private static HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes current
                ? current.getRequest()
                : null;
    }

    /**
     * The address of a path, below the one that the client has asked for.
     *
     * <p>A client that has come to {@code /v2/} must not be sent to {@code /repository/…/v2/}. With
     * its older image store (overlay2), Docker sends its login only to addresses below the
     * {@code /v2/} where it was asked for it, and uploads failed with 401 (recorded with 29.10.2).
     */
    private static String address(String repository, HttpServletRequest request, String path) {
        boolean atRoot = request != null && request.getAttribute(RepositoryRouter.ADDRESSED_AT_ROOT) != null;
        return (atRoot ? "/" : "/repository/" + repository + "/") + path;
    }

    /**
     * Where a push goes on. Through a group that is the group: the client has a login for that,
     * and not necessarily for the member that stores the image.
     */
    private static String location(RepositoryConfig repo, HttpServletRequest request, String path) {
        return address(RepositoryRouter.requestedRepository(request, repo), request, path);
    }

    /**
     * Answers with a list of names, or the page of it that {@code n} and {@code last} ask for.
     * If there are more, the {@code Link} header points to the next page.
     */
    private FormatResponse listNames(
            HttpServletRequest request,
            String self,
            String field,
            Map<String, Object> otherFields,
            BiFunction<Integer, String, DockerAssets.Names> query) {
        Integer limit = null;
        String requested = queryParameter(request, "n");
        if (requested != null) {
            if (!requested.matches("\\d{1,9}")) {
                return DockerErrors.error(400, "PAGINATION_NUMBER_INVALID", "invalid number of results requested");
            }
            limit = Integer.valueOf(requested);
        }
        DockerAssets.Names page = query.apply(limit, queryParameter(request, "last"));

        Map<String, Object> document = new HashMap<>(otherFields);
        document.put(field, page.names());
        byte[] bytes = formatJson(document).getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new HashMap<>(DockerErrors.VERSION_HEADER);
        if (page.more() && !page.names().isEmpty()) {
            headers.put("Link", "<" + self + "?n=" + limit + "&last="
                    + URLEncoder.encode(page.names().getLast(), StandardCharsets.UTF_8) + ">; rel=\"next\"");
        }
        return new ContentResponse(
                new ByteArrayInputStream(bytes), "application/json", bytes.length, headers, Map.of());
    }

    private FormatResponse getManifest(RepositoryConfig repo, String imageName, String reference) {
        AssetEntity asset = assetRepository
                .findByRepositoryIdAndPath(repo.id(), DockerAssets.manifestPath(imageName, reference))
                .orElse(null);
        if (asset == null) {
            return DockerErrors.error(404, "MANIFEST_UNKNOWN", "manifest unknown");
        }
        String contentType = asset.getContentType() != null ? asset.getContentType() : DEFAULT_MANIFEST_TYPE;

        // Older versions could delete the content of one row together with another. The same
        // manifest is usually stored under a tag and under its digest.
        Optional<Blob> stored = assetStore.open(asset)
                .or(() -> openFirst(copies(repo, asset.getChecksumSha256(), "/manifests/")));
        if (stored.isEmpty()) {
            log.error("Manifest {} in '{}' has no content: blob {} is missing",
                    asset.getPath(), repo.name(), asset.getBlobRef());
            return DockerErrors.error(404, "MANIFEST_UNKNOWN", "manifest has no content, push the image again");
        }
        try (Blob blob = stored.get()) {
            byte[] manifest = blob.inputStream().readAllBytes();
            String digest = asset.getChecksumSha256() != null
                    ? DockerDigest.PREFIX + asset.getChecksumSha256()
                    : DockerDigest.of(manifest);
            Map<String, String> headers = new HashMap<>(DockerErrors.VERSION_HEADER);
            headers.put("Docker-Content-Digest", digest);
            headers.put("Content-Type", contentType);
            recordDownload(repo, imageName, asset);
            return new ContentResponse(
                    new ByteArrayInputStream(manifest), contentType, manifest.length, headers, Map.of());
        } catch (IOException e) {
            log.error("Failed to read manifest {} of {}", reference, imageName, e);
            return DockerErrors.error(500, "UNKNOWN", "Failed to read manifest");
        }
    }

    /**
     * Notes the use of a manifest, for the cleanup policies.
     *
     * <p>It counts for all names of the manifest. Which one a client asks for depends on the
     * client: Docker and containerd look up the tag with a HEAD request and then download by
     * digest, if they do not have the image yet. So the HEAD counts as well; it is all that is seen
     * of an image that is in use every day (recorded with Docker 29.10.2, both image stores).
     * Podman, Buildah, Skopeo, crane and Helm download the tag itself.
     */
    private void recordDownload(RepositoryConfig repo, String imageName, AssetEntity asset) {
        Instant last = asset.getLastDownloaded();
        if (last != null && last.isAfter(Instant.now().minus(DownloadTracker.RESOLUTION))) {
            return;
        }
        List<AssetEntity> names = copies(repo, asset.getChecksumSha256(), DockerAssets.manifestPath(imageName, ""));
        (names.isEmpty() ? List.of(asset) : names).forEach(downloadTracker::recordDownload);
    }

    private Optional<Blob> openFirst(List<AssetEntity> copies) {
        return copies.stream().map(assetStore::open).flatMap(Optional::stream).findFirst();
    }

    /** All manifests, or all blobs, of the repository with this content. */
    private List<AssetEntity> copies(RepositoryConfig repo, String checksum, String kind) {
        if (checksum == null) {
            return List.of();
        }
        return assetRepository.findByRepositoryIdAndChecksumSha256(repo.id(), checksum).stream()
                .filter(asset -> asset.getPath().contains(kind))
                .toList();
    }

    private FormatResponse getBlob(RepositoryConfig repo, String imageName, String digest) {
        return openFirst(findBlob(repo, imageName, digest))
                .<FormatResponse>map(blob -> new ContentResponse(
                        blob.inputStream(), BLOB_TYPE, blob.properties().size(), blobHeaders(digest), Map.of()))
                .orElseGet(DockerRequestHandler::blobUnknown);
    }

    /**
     * Answers whether a blob is there. That is what a client asks before it uploads a layer,
     * and after a yes it does not, so the layer has to stay from now on.
     */
    private FormatResponse headBlob(RepositoryConfig repo, String imageName, String digest) {
        AssetEntity asset = findBlob(repo, imageName, digest).stream()
                .filter(candidate -> assetStore.hasContent(candidate.getBlobRef()))
                .findFirst()
                .orElse(null);
        if (asset == null) {
            return blobUnknown();
        }
        assets.announced(asset.getId());
        long size = asset.getSize() == null ? -1 : asset.getSize();
        return new ContentResponse(InputStream.nullInputStream(), BLOB_TYPE, size, blobHeaders(digest), Map.of());
    }

    /**
     * The rows of the repository that have this blob, the one of the image itself first. The
     * others count as well: images pushed to an older version can rely on the layer of
     * another image without having a row of their own.
     */
    private List<AssetEntity> findBlob(RepositoryConfig repo, String imageName, String digest) {
        String ownPath = DockerAssets.blobPath(imageName, digest);
        return copies(repo, DockerDigest.hex(digest).orElse(null), "/blobs/").stream()
                .sorted(Comparator.comparing((AssetEntity asset) -> !asset.getPath().equals(ownPath)))
                .toList();
    }

    private static FormatResponse blobUnknown() {
        return DockerErrors.error(404, "BLOB_UNKNOWN", "blob unknown to registry");
    }

    /** A blob never changes, so a client may continue an interrupted download. */
    private static Map<String, String> blobHeaders(String digest) {
        Map<String, String> headers = new HashMap<>(DockerErrors.VERSION_HEADER);
        headers.put("Docker-Content-Digest", digest);
        headers.put("ETag", "\"" + digest + "\"");
        headers.put("Accept-Ranges", "bytes");
        return headers;
    }

    private FormatResponse putManifest(
            RepositoryConfig repo, String imageName, String reference, HttpServletRequest request) {
        try {
            byte[] manifestBytes = request.getInputStream().readNBytes(DockerProxy.MAX_DOCUMENT_BYTES + 1);
            if (manifestBytes.length > DockerProxy.MAX_DOCUMENT_BYTES) {
                return DockerErrors.error(413, "MANIFEST_INVALID", "manifest is larger than 4 MiB");
            }
            String digestString = DockerDigest.of(manifestBytes);
            boolean byDigest = reference.startsWith(DockerDigest.PREFIX);
            if (byDigest && !reference.equals(digestString)) {
                return DockerErrors.error(400, "DIGEST_INVALID", "provided digest does not match uploaded content");
            }
            DockerManifestContent content;
            try {
                content = DockerManifestContent.parse(manifestBytes);
            } catch (IOException e) {
                return DockerErrors.error(400, "MANIFEST_INVALID", "manifest invalid: not a Docker or OCI manifest");
            }

            String contentType = request.getContentType();
            if (contentType == null || contentType.isBlank()) {
                contentType = DEFAULT_MANIFEST_TYPE;
            }
            // Detect manifest list / OCI index from the body if content type is generic
            contentType = resolveManifestContentType(contentType, manifestBytes);

            boolean isManifestList = DockerManifestList.isManifestListMediaType(contentType);

            boolean mayMoveTag = repo.writePolicy() != WritePolicy.ALLOW_ONCE && !repo.replacingDenied();
            if (!mayMoveTag && movesExistingTag(repo, imageName, reference, digestString)) {
                return tagMustStay(repo, imageName, reference);
            }

            String tag = byDigest ? null : reference;
            Set<String> missing = assets.storeManifest(
                    repo, imageName, tag, digestString, contentType, manifestBytes, content, mayMoveTag,
                    origin(request));
            String requested = RepositoryRouter.requestedRepository(request, repo);
            if (!missing.isEmpty() && !requested.equals(repo.name())) {
                group.bring(requested, repo, imageName, missing, origin(request));
                missing = assets.storeManifest(
                        repo, imageName, tag, digestString, contentType, manifestBytes, content, mayMoveTag,
                        origin(request));
            }
            if (!missing.isEmpty()) {
                log.warn("Rejected manifest {}:{} in '{}': the repository does not have {}",
                        imageName, reference, repo.name(), missing);
                return DockerErrors.error(400, "MANIFEST_BLOB_UNKNOWN",
                        "blob unknown to registry: " + String.join(", ", missing));
            }

            String tagPath = DockerAssets.manifestPath(imageName, reference);

            // Parse manifest to log layer/platform info (best-effort)
            parseManifestInfo(manifestBytes, imageName, reference, isManifestList);

            Map<String, String> headers = Map.of(
                    "Docker-Content-Digest", digestString,
                    "Docker-Distribution-API-Version", "registry/2.0",
                    "Location", location(repo, request, DockerAssets.manifestPath(imageName, digestString)));

            return new CreatedResponse(tagPath, headers);

        } catch (TagExistsException e) {
            // Another push has been faster than this one.
            return tagMustStay(repo, imageName, reference);
        } catch (IOException e) {
            log.error("Failed to read manifest upload for {}/{}", imageName, reference, e);
            return DockerErrors.error(500, "UNKNOWN", "Failed to read manifest");
        }
    }

    private FormatResponse tagMustStay(RepositoryConfig repo, String imageName, String tag) {
        String reason = "the tag " + imageName + ":" + tag + " already exists";
        return repo.writePolicy() == WritePolicy.ALLOW_ONCE
                ? writeRefused(400, "Repository does not allow updating assets: " + repo.displayName()
                        + " (" + reason + ")")
                : writeRefused(403, WritePolicyGuard.replacingDeniedMessage(repo, reason));
    }

    private static DockerAssets.Origin origin(HttpServletRequest request) {
        return new DockerAssets.Origin(request.getRemoteUser(), request.getRemoteAddr());
    }

    /**
     * Whether a push would point a tag at another image. Pushing the same image again changes
     * nothing, and neither does a manifest addressed by its digest: images for several platforms
     * are pushed that way before their tag.
     */
    private boolean movesExistingTag(RepositoryConfig repo, String imageName, String reference, String digest) {
        String checksum = DockerDigest.hex(digest).orElse(null);
        return !reference.startsWith("sha256:")
                && assetRepository
                        .findByRepositoryIdAndPath(repo.id(), "v2/" + imageName + "/manifests/" + reference)
                        .filter(tag -> !Objects.equals(checksum, tag.getChecksumSha256()))
                        .isPresent();
    }

    /** Docker clients print the message of the first error in the body. */
    private FormatResponse writeRefused(int status, String message) {
        return new ErrorResponseWithHeaders(status, message, Map.of(), formatJson(Map.of(
                "errors", List.of(Map.of("code", "DENIED", "message", message, "detail", message)))));
    }

    /**
     * Reads a parameter from the query string only.
     *
     * <p>Not {@code request.getParameter}: for a POST labelled
     * {@code application/x-www-form-urlencoded} (the default of
     * {@code curl --data-binary}) the container answers that by parsing the body as a
     * form, and the blob is gone before it can be stored.
     */
    private static String queryParameter(HttpServletRequest request, String name) {
        String value = UriComponentsBuilder.newInstance()
                .query(request.getQueryString())
                .build()
                .getQueryParams()
                .getFirst(name);
        return value == null ? null : URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private FormatResponse initiateBlobUpload(RepositoryConfig repo, String imageName, HttpServletRequest request) {
        try {
            // Check for monolithic upload (POST with digest parameter)
            String digest = queryParameter(request, "digest");
            if (digest != null) {
                if (!DockerDigest.isValid(digest)) {
                    return invalidDigest();
                }
                DockerUploads.Upload upload = uploads.start(repo.id(), imageName);
                return completeBlobUpload(repo, imageName, upload, digest, request);
            }

            // Mount: the client knows that another image has this layer
            String mount = queryParameter(request, "mount");
            if (DockerDigest.isValid(mount) && assets.mountBlob(repo, imageName, mount, origin(request))) {
                return blobCreated(repo, imageName, mount, request);
            }

            DockerUploads.Upload upload = uploads.start(repo.id(), imageName);
            return new EmptyResponse(202, uploadHeaders(repo, imageName, upload, request));
        } catch (IOException e) {
            log.error("Failed to start an upload for {}", imageName, e);
            return DockerErrors.error(500, "UNKNOWN", "Failed to initiate upload");
        }
    }

    private FormatResponse uploadBlobChunk(
            RepositoryConfig repo, String imageName, String uploadUuid, HttpServletRequest request) {
        DockerUploads.Upload upload = uploads.find(uploadUuid, repo.id(), imageName).orElse(null);
        if (upload == null) {
            return uploadUnknown();
        }
        try {
            if (!upload.append(request.getInputStream(), chunkStart(request))) {
                return outOfOrder(repo, imageName, upload, request);
            }
            return new EmptyResponse(202, uploadHeaders(repo, imageName, upload, request));
        } catch (IOException e) {
            log.warn("Blob chunk for upload {} broke off: {}", uploadUuid, e.getMessage());
            return DockerErrors.error(500, "UNKNOWN", "Failed to process blob chunk");
        }
    }

    private FormatResponse completeBlobUpload(
            RepositoryConfig repo, String imageName, String uploadUuid, String digest, HttpServletRequest request) {
        DockerUploads.Upload upload = uploads.find(uploadUuid, repo.id(), imageName).orElse(null);
        if (upload == null) {
            return uploadUnknown();
        }
        if (!DockerDigest.isValid(digest)) {
            return invalidDigest();
        }
        return completeBlobUpload(repo, imageName, upload, digest, request);
    }

    /** Adds the body of the request, which is the last chunk or the whole blob, and stores the result. */
    private FormatResponse completeBlobUpload(
            RepositoryConfig repo,
            String imageName,
            DockerUploads.Upload upload,
            String digest,
            HttpServletRequest request) {
        try {
            if (!upload.append(request.getInputStream(), chunkStart(request))) {
                return outOfOrder(repo, imageName, upload, request);
            }
        } catch (IOException e) {
            log.warn("Last chunk for upload {} broke off: {}", upload.id(), e.getMessage());
            return DockerErrors.error(500, "UNKNOWN", "Failed to complete blob upload");
        }
        try {
            assets.storeBlob(repo, imageName, digest, out -> Files.copy(upload.file(), out), origin(request));
            log.info("Docker blob upload complete: repo={} image={} digest={} size={}",
                    repo.name(), imageName, digest, upload.length());
            return blobCreated(repo, imageName, digest, request);
        } catch (WrongDigestException e) {
            log.warn("Blob digest mismatch: expected={} computed={}", digest, e.actual());
            return DockerErrors.error(400, "DIGEST_INVALID", "provided digest does not match uploaded content");
        } finally {
            uploads.discard(upload);
        }
    }

    private static FormatResponse blobCreated(
            RepositoryConfig repo, String imageName, String digest, HttpServletRequest request) {
        String blobPath = DockerAssets.blobPath(imageName, digest);
        return new CreatedResponse(blobPath, Map.of(
                "Docker-Content-Digest", digest,
                "Docker-Distribution-API-Version", "registry/2.0",
                "Location", location(repo, request, blobPath)));
    }

    private static Map<String, String> uploadHeaders(
            RepositoryConfig repo, String imageName, DockerUploads.Upload upload, HttpServletRequest request) {
        return Map.of(
                "Docker-Upload-UUID", upload.id(),
                "Docker-Distribution-API-Version", "registry/2.0",
                "Location", location(repo, request, "v2/" + imageName + "/blobs/uploads/" + upload.id()),
                "Range", "0-" + Math.max(0, upload.length() - 1));
    }

    /** Where the client believes this chunk to start: {@code Content-Range: 0-1023}. */
    private static Optional<Long> chunkStart(HttpServletRequest request) {
        String header = request.getHeader("Content-Range");
        Matcher range = CONTENT_RANGE.matcher(header == null ? "" : header.trim());
        return range.matches() ? Optional.of(Long.valueOf(range.group(1))) : Optional.empty();
    }

    private static FormatResponse outOfOrder(
            RepositoryConfig repo, String imageName, DockerUploads.Upload upload, HttpServletRequest request) {
        return DockerErrors.error(416, "BLOB_UPLOAD_INVALID", "chunk does not continue the upload",
                uploadHeaders(repo, imageName, upload, request));
    }

    private static FormatResponse uploadUnknown() {
        return DockerErrors.error(404, "BLOB_UPLOAD_UNKNOWN", "blob upload unknown to registry");
    }

    private static FormatResponse invalidDigest() {
        return DockerErrors.error(400, "DIGEST_INVALID", "expected a digest of the form sha256:<64 hex digits>");
    }

    private static FormatResponse deleted(boolean found, String errorCode, String errorMessage) {
        return found
                ? new EmptyResponse(202, DockerErrors.VERSION_HEADER)
                : DockerErrors.error(404, errorCode, errorMessage);
    }

    // ---- Helper methods ----

    private void parseManifestInfo(byte[] manifestBytes, String imageName, String reference, boolean isManifestList) {
        try {
            JsonNode root = objectMapper.readTree(manifestBytes);
            int schemaVersion = root.has("schemaVersion") ? root.get("schemaVersion").asInt() : 0;
            String mediaType = root.has("mediaType") ? root.get("mediaType").asText() : "unknown";

            if (isManifestList) {
                int platformCount = root.has("manifests") ? root.get("manifests").size() : 0;
                log.info("Docker manifest list pushed: image={} ref={} schemaVersion={} mediaType={} platforms={}",
                        imageName, reference, schemaVersion, mediaType, platformCount);

                if (root.has("manifests")) {
                    for (JsonNode manifestRef : root.get("manifests")) {
                        String digest = manifestRef.has("digest") ? manifestRef.get("digest").asText() : "unknown";
                        String platformDesc = "unknown";
                        if (manifestRef.has("platform")) {
                            JsonNode platform = manifestRef.get("platform");
                            String os = platform.has("os") ? platform.get("os").asText() : "";
                            String arch = platform.has("architecture") ? platform.get("architecture").asText() : "";
                            String variant = platform.has("variant") ? platform.get("variant").asText() : "";
                            platformDesc = os + "/" + arch + (variant.isEmpty() ? "" : "/" + variant);
                        }
                        log.info("  Platform {}: digest={}", platformDesc, digest);
                    }
                }
            } else {
                log.info("Docker manifest pushed: image={} ref={} schemaVersion={} mediaType={}",
                        imageName, reference, schemaVersion, mediaType);

                if (root.has("layers")) {
                    int layerCount = root.get("layers").size();
                    log.info("Docker manifest has {} layers", layerCount);
                }
            }
        } catch (Exception e) {
            log.debug("Could not parse manifest JSON for {}/{}: {}", imageName, reference, e.getMessage());
        }
    }

    /**
     * Resolves the actual manifest content type by inspecting the body when the provided
     * Content-Type header is generic or absent.
     *
     * <p>Docker clients typically send the correct Content-Type, but some older clients or
     * tools may not. This method parses the manifest JSON to detect manifest lists and
     * OCI indexes based on the {@code mediaType} field in the body.
     */
    private String resolveManifestContentType(String headerContentType, byte[] manifestBytes) {
        // If the client already sent a specific Docker/OCI media type, trust it
        if (headerContentType != null && (
                headerContentType.contains("vnd.docker.distribution.manifest")
                || headerContentType.contains("vnd.oci.image"))) {
            return headerContentType;
        }

        // Try to detect from the body's mediaType field
        try {
            JsonNode root = objectMapper.readTree(manifestBytes);
            if (root.has("mediaType")) {
                String bodyMediaType = root.get("mediaType").asText();
                if (bodyMediaType != null && !bodyMediaType.isBlank()) {
                    return bodyMediaType;
                }
            }
        } catch (Exception e) {
            log.debug("Could not parse manifest to detect media type: {}", e.getMessage());
        }

        return headerContentType;
    }

    private String formatJson(Map<String, ?> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
