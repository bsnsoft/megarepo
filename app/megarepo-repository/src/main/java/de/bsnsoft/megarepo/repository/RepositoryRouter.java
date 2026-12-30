package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.format.CanonicalPaths;
import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.EmptyResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.RedirectResponse;
import de.bsnsoft.megarepo.core.format.RefusedUpload;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.core.security.UploadPermission;
import de.bsnsoft.megarepo.repository.firewall.FirewallBlockProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallBlockResponse;
import de.bsnsoft.megarepo.repository.firewall.FirewallDownloadObserver;
import de.bsnsoft.megarepo.repository.firewall.FirewallEnforcementService;
import de.bsnsoft.megarepo.repository.firewall.FirewallEvaluation;
import de.bsnsoft.megarepo.repository.firewall.FirewallRequestContext;
import de.bsnsoft.megarepo.repository.firewall.UploadBlockedException;
import de.bsnsoft.megarepo.repository.group.GroupHandler;
import de.bsnsoft.megarepo.repository.nvd.NvdFirewallService;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.springframework.web.bind.annotation.RequestMethod.DELETE;
import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.HEAD;
import static org.springframework.web.bind.annotation.RequestMethod.PATCH;
import static org.springframework.web.bind.annotation.RequestMethod.POST;
import static org.springframework.web.bind.annotation.RequestMethod.PUT;

@RestController
public class RepositoryRouter {

    private static final Logger log = LoggerFactory.getLogger(RepositoryRouter.class);

    /**
     * A request attribute, present if the client has not named a repository but asked for {@code /v2/},
     * where Docker clients go. Addresses in the answer have to stay there.
     */
    public static final String ADDRESSED_AT_ROOT = RepositoryRouter.class.getName() + ".ADDRESSED_AT_ROOT";

    private final RepositoryConfigService repositoryConfigService;
    private final FormatRegistry formatRegistry;
    private final GroupHandler groupHandler;
    private final AuditService auditService;
    private final ActivityBroadcaster activityBroadcaster;
    private final NvdFirewallService nvdFirewallService;
    private final FirewallDownloadObserver firewallDownloadObserver;
    private final FirewallEnforcementService firewallEnforcementService;
    private final FirewallBlockProperties firewallBlockProperties;
    private final RoutingRules routingRules;
    private final CallerPermissions caller;
    private final HostedPaths hostedPaths;

    public RepositoryRouter(
            RepositoryConfigService repositoryConfigService,
            FormatRegistry formatRegistry,
            GroupHandler groupHandler,
            AuditService auditService,
            ActivityBroadcaster activityBroadcaster,
            NvdFirewallService nvdFirewallService,
            FirewallDownloadObserver firewallDownloadObserver,
            FirewallEnforcementService firewallEnforcementService,
            FirewallBlockProperties firewallBlockProperties,
            RoutingRules routingRules,
            CallerPermissions caller,
            HostedPaths hostedPaths) {
        this.repositoryConfigService = repositoryConfigService;
        this.formatRegistry = formatRegistry;
        this.groupHandler = groupHandler;
        this.auditService = auditService;
        this.activityBroadcaster = activityBroadcaster;
        this.nvdFirewallService = nvdFirewallService;
        this.firewallDownloadObserver = firewallDownloadObserver;
        this.firewallEnforcementService = firewallEnforcementService;
        this.firewallBlockProperties = firewallBlockProperties;
        this.routingRules = routingRules;
        this.caller = caller;
        this.hostedPaths = hostedPaths;
    }

    @RequestMapping(
            value = "/repository/{repoName}/**",
            method = {GET, HEAD})
    public void handleGet(
            @PathVariable String repoName,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        long startTime = System.currentTimeMillis();
        String requestedPath = extractPath(request, repoName);
        if (requestedPath == null) {
            sendError(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid path: path traversal not allowed");
            return;
        }
        Optional<RepositoryConfig> maybeRepo = repositoryConfigService.getRepository(repoName);
        if (maybeRepo.isEmpty()) {
            sendError(response, HttpServletResponse.SC_NOT_FOUND, "Repository not found: " + repoName);
            return;
        }
        RepositoryConfig repo = maybeRepo.get();
        if (!repo.online()) {
            sendError(
                    response,
                    HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Repository '%s' is offline".formatted(repoName));
            return;
        }
        String path = hostedPaths.of(repo, canonicalPath(repo, requestedPath));

        FormatResponse formatResponse;
        // The repository the firewall has to judge, which is not always the one
        // in the URL. See the comment on `resolvedRepo` below.
        RepositoryConfig resolvedRepo = repo;
        String viaGroup = null;
        if (repo.type() == RepositoryType.GROUP) {
            GroupHandler.GroupResponse group = groupHandler.handleGet(repo, path, request);
            formatResponse = group.response();
            if (group.servedBy() != null) {
                // A group is routing, not storage. The artifact, its component,
                // its advisories and the firewall configuration that governs it
                // all belong to the member that just resolved it, so that is the
                // repository the firewall must be asked about — asking the group
                // finds no asset and no config and therefore always says "serve"
                // (osTicket #155155).
                resolvedRepo = group.servedBy();
                viaGroup = repo.name();
            }
        } else {
            FormatPlugin plugin = formatRegistry.getPlugin(repo.format());
            FormatRequestHandler handler = plugin.getRequestHandler();
            formatResponse =
                    switch (repo.type()) {
                        case HOSTED -> handler.handleHostedGet(repo, path, request);
                        case PROXY -> routingRules.refusedBy(repo, handler, path)
                                .map(rule -> keptBack(handler, repo, path, rule))
                                .orElseGet(() -> handler.handleProxyGet(repo, path, request));
                        case GROUP -> throw new IllegalStateException("Unreachable");
                    };
        }

        // The handler has already opened the content. Whatever happens from here on —
        // a HEAD request, a firewall block, a client that hangs up — it is closed again.
        try {
            // The firewalls look the asset up by its path, which a member can keep under another spelling.
            serve(formatResponse, repo, resolvedRepo, viaGroup, hostedPaths.of(resolvedRepo, path), startTime,
                    request, response);
        } finally {
            closeContent(formatResponse);
        }
    }

    private static FormatResponse keptBack(
            FormatRequestHandler handler, RepositoryConfig repo, String path, String rule) {
        return handler.refusal(path, ErrorResponseWithHeaders.readable(403,
                "The routing rule '%s' of repository '%s' does not allow this path".formatted(rule, repo.name())));
    }

    /**
     * Lets the firewalls judge what a GET or HEAD resolved to, writes the response,
     * and records the download.
     *
     * @param repo         the repository in the URL
     * @param resolvedRepo the repository the artifact comes from: {@code repo} itself, or
     *                     the member that answered for a group
     * @param viaGroup     the name of that group, or {@code null}
     */
    private void serve(
            FormatResponse formatResponse,
            RepositoryConfig repo,
            RepositoryConfig resolvedRepo,
            String viaGroup,
            String path,
            long startTime,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        // Both firewalls run here, before the response is written, because this
        // is the last point at which a refusal is still possible: once
        // writeResponse has streamed the content, there is nothing left to
        // withhold.
        boolean firewallAlreadyEvaluated = false;
        if (formatResponse instanceof ContentResponse content) {
            String currentUser = currentUser(request);
            // resolvedRepo, not repo: through a group the asset row lives in the
            // member, and looking it up under the group's id finds nothing and
            // allows everything.
            var nvdResult = nvdFirewallService.checkDownload(
                    resolvedRepo.id(), path, resolvedRepo.name(), currentUser);
            if (nvdResult.blocked()) {
                writeNvdBlockResponse(response, nvdResult);
                return;
            }

            // Repository firewall enforcement (osTicket #155155).
            //
            // A no-op unless the global enforcement switch is on AND this
            // repository is in QUARANTINE mode; in every other case this returns
            // NOT_ENFORCING without a query and the observation hook after
            // writeResponse handles the download exactly as it did before.
            //
            // The call never throws by contract, and the catch is not redundancy
            // for its own sake: "a firewall fault never costs a client its
            // artifact" is a requirement, and a requirement that rests on a
            // collaborator keeping a promise is one refactor away from false.
            // Note the asymmetry — a fault here serves the artifact, because a
            // broken firewall must fail towards availability. Only a *decided*
            // block withholds anything.
            //
            // Through a group this judges the member that resolved the artifact,
            // with that member's mode, policy and fail mode. The group is a
            // routing table: its own firewall configuration does not enter into
            // it, and cannot — the component is not in the group.
            //
            // The member's *type* travels with the call: TYPOSQUAT and
            // NAMESPACE_CONFUSION both hinge on whether the artifact came from
            // upstream, and the router already holds the RepositoryConfig, so
            // passing it costs nothing where re-reading it would cost a query on
            // every enforced download.
            FirewallEvaluation verdict;
            try {
                verdict = firewallEnforcementService.evaluate(
                        resolvedRepo.id(), resolvedRepo.name(), resolvedRepo.type(), path,
                        new FirewallRequestContext(
                                currentUser, clientIp(request), path, request.getMethod(), viaGroup));
            } catch (RuntimeException e) {
                log.warn("Repository firewall enforcement failed for {}/{} — the download was served",
                        resolvedRepo.name(), path, e);
                verdict = null;
            }
            if (verdict != null) {
                firewallAlreadyEvaluated = verdict.enforcementEvaluated();
                if (verdict.blocked()) {
                    writeFirewallBlockResponse(request, response, verdict, new FirewallBlockResponse.Context(
                            viaGroup, externalBaseUrl(request), firewallBlockProperties));
                    return;
                }
            }
        }

        writeResponse(formatResponse, request, response);

        if (formatResponse instanceof ContentResponse content) {
            long durationMs = System.currentTimeMillis() - startTime;
            String user = currentUser(request);
            String ip = clientIp(request);
            if ("HEAD".equalsIgnoreCase(request.getMethod())) {
                auditService.logHead(user, repo.name(), path, repo.format(), ip, durationMs);
            } else {
                RepositoryMetrics.countDownload();
                auditService.logDownload(user, repo.name(), path, repo.format(), content.contentLength(), ip, durationMs);
                activityBroadcaster.broadcast(new ActivityEvent(
                        Instant.now(), user, "DOWNLOAD", repo.name(), path, repo.format(), content.contentLength(), durationMs, null));
            }

            // Repository firewall observation — AUDIT (osTicket #155155).
            //
            // Skipped when enforcement already evaluated this download above:
            // that path did the same lookup and recorded a richer row, and
            // running both would double every violation for an enforcing
            // repository.
            //
            // Placed here, after writeResponse, on purpose. Observation never
            // refuses anything, and evaluating it before the fetch would put a
            // database round trip on the critical path of every download in
            // exchange for nothing. Sitting behind the completed response is
            // also the strongest available guarantee that AUDIT "serves anyway":
            // by the time this runs, the bytes are gone.
            //
            // The call is void, non-blocking and exception-free by contract; the
            // catch is the same belt-and-braces as above.
            //
            // Attributed to the member that resolved the artifact, for the same
            // reason enforcement is: a violation row naming a group would name a
            // repository the component is not in, and the operator who reads it
            // would have nowhere to go and fix it. Which group the request came
            // through is kept in the row's request context instead.
            if (!firewallAlreadyEvaluated) {
                try {
                    firewallDownloadObserver.observeDownload(
                            resolvedRepo.id(), resolvedRepo.name(), path,
                            new FirewallRequestContext(user, ip, path, request.getMethod(), viaGroup));
                } catch (RuntimeException e) {
                    log.warn("Repository firewall observation failed for {}/{} — the download was served",
                            resolvedRepo.name(), path, e);
                }
            }
        }
    }

    @RequestMapping(
            value = {"/repository/{repoName}/**", "/repository/{repoName}"},
            method = PUT)
    public void handlePut(
            @PathVariable String repoName,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        if (!isAuthenticated()) {
            sendError(response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required for write operations");
            return;
        }
        String path = extractPath(request, repoName);
        if (path == null) {
            refuseUpload(request, response, HttpServletResponse.SC_BAD_REQUEST, "Invalid path: path traversal not allowed");
            return;
        }
        Optional<RepositoryConfig> maybeRepo = repositoryConfigService.getRepository(repoName);
        if (maybeRepo.isEmpty()) {
            refuseUpload(request, response, HttpServletResponse.SC_NOT_FOUND, "Repository not found: " + repoName);
            return;
        }
        RepositoryConfig repo = maybeRepo.get();
        if (!repo.online()) {
            refuseUpload(
                    request,
                    response,
                    HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Repository '%s' is offline".formatted(repoName));
            return;
        }
        if (repo.type() == RepositoryType.PROXY) {
            refuseUpload(
                    request,
                    response,
                    HttpServletResponse.SC_BAD_REQUEST,
                    "Nothing can be uploaded to '%s': it is a proxy repository".formatted(repoName));
            return;
        }

        FormatResponse formatResponse;
        try {
            if (repo.type() == RepositoryType.GROUP) {
                formatResponse = groupHandler.handlePut(repo, path, request);
            } else {
                path = hostedPaths.of(repo, path);
                FormatPlugin plugin = formatRegistry.getPlugin(repo.format());
                FormatRequestHandler handler = plugin.getRequestHandler();
                formatResponse = handler.handleHostedPut(UploadPermission.apply(request, repo), path, request);
            }
        } catch (UploadBlockedException e) {
            // The handler asked the repository firewall before it stored anything, see
            // FirewallUploadGate.
            RefusedUpload.drain(request, response);
            writeFirewallBlockResponse(request, response, e.evaluation(), e.context());
            return;
        }

        if (formatResponse instanceof ErrorResponse
                || formatResponse instanceof ErrorResponseWithHeaders
                || formatResponse instanceof NotFoundResponse) {
            RefusedUpload.drain(request, response);
        }
        if (formatResponse instanceof ErrorResponse error && error.statusCode() < 500) {
            // Whoever may publish here has to be told what is wrong with the file. What went wrong
            // inside is for the log.
            formatResponse = refusal(error.statusCode(), error.message());
        }
        writeResponse(formatResponse, request, response);

        if (formatResponse instanceof CreatedResponse) {
            RepositoryMetrics.countUpload();
            long size = Math.max(request.getContentLengthLong(), 0);
            String user = currentUser(request);
            auditService.logUpload(user, repoName, path, repo.format(), size, clientIp(request));
            activityBroadcaster.broadcast(new ActivityEvent(
                    Instant.now(), user, "UPLOAD", repoName, path, repo.format(), size, 0L, null));
        }
    }

    private void refuseUpload(HttpServletRequest request, HttpServletResponse response, int status, String message)
            throws IOException {
        RefusedUpload.drain(request, response);
        writeErrorWithHeaders(refusal(status, message), response);
    }

    private static ErrorResponseWithHeaders refusal(int status, String message) {
        return ErrorResponseWithHeaders.refusal(status, HttpStatus.valueOf(status).getReasonPhrase(), message);
    }

    @RequestMapping(value = "/repository/{repoName}/**", method = DELETE)
    public void handleDelete(
            @PathVariable String repoName,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        if (!isAuthenticated()) {
            sendError(response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required for write operations");
            return;
        }
        String path = extractPath(request, repoName);
        if (path == null) {
            sendError(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid path: path traversal not allowed");
            return;
        }
        Optional<RepositoryConfig> maybeRepo = repositoryConfigService.getRepository(repoName);
        if (maybeRepo.isEmpty()) {
            sendError(response, HttpServletResponse.SC_NOT_FOUND, "Repository not found: " + repoName);
            return;
        }
        RepositoryConfig repo = maybeRepo.get();
        if (!repo.online()) {
            sendError(
                    response,
                    HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Repository '%s' is offline".formatted(repoName));
            return;
        }
        if (repo.type() != RepositoryType.HOSTED) {
            sendError(
                    response,
                    HttpServletResponse.SC_BAD_REQUEST,
                    "DELETE is only supported for hosted repositories");
            return;
        }
        path = hostedPaths.of(repo, canonicalPath(repo, path));

        FormatPlugin plugin = formatRegistry.getPlugin(repo.format());
        FormatRequestHandler handler = plugin.getRequestHandler();
        FormatResponse formatResponse = handler.handleHostedDelete(repo, path, request);
        writeResponse(formatResponse, request, response);

        if (!(formatResponse instanceof ErrorResponse)
                && !(formatResponse instanceof ErrorResponseWithHeaders)
                && !(formatResponse instanceof NotFoundResponse)) {
            String user = currentUser(request);
            auditService.logDelete(user, repoName, path, repo.format(), clientIp(request));
            activityBroadcaster.broadcast(new ActivityEvent(
                    Instant.now(), user, "DELETE", repoName, path, repo.format(), null, 0L, null));
        }
    }

    @RequestMapping(
            value = {"/repository/{repoName}/**", "/repository/{repoName}"},
            method = POST)
    public void handlePost(
            @PathVariable String repoName,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        // POST is used by PyPI twine (multipart upload) and Docker Registry V2 API
        // (blob upload initiation). Route through the same path as PUT — the format
        // handler differentiates.
        handlePut(repoName, request, response);
    }

    @RequestMapping(
            value = {"/repository/{repoName}/**", "/repository/{repoName}"},
            method = PATCH)
    public void handlePatch(
            @PathVariable String repoName,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        // PATCH is used by Docker Registry V2 API for chunked blob uploads.
        // Route through the same path as PUT — the format handler differentiates.
        handlePut(repoName, request, response);
    }

    /** Several paths can name the same file; from here on there is only the one it is stored under. */
    private String canonicalPath(RepositoryConfig repo, String path) {
        return formatRegistry.getPlugin(repo.format()).getRequestHandler() instanceof CanonicalPaths paths
                ? paths.canonicalPath(path)
                : path;
    }

    /**
     * Extracts the artifact path from the request URI.
     * Returns null if the path contains directory traversal sequences.
     * Decodes %2F in the path for npm scoped packages (@scope%2Fname),
     * since getRequestURI() returns the original encoded form.
     */
    private String extractPath(HttpServletRequest request, String repoName) {
        String requestUri = request.getRequestURI();
        String prefix = "/repository/" + repoName + "/";
        int index = requestUri.indexOf(prefix);
        if (index == -1) {
            return "";
        }
        String path = requestUri.substring(index + prefix.length());
        // Decode %2F/%2f to / for npm scoped packages (e.g. @scope%2Fpackage -> @scope/package)
        path = path.replace("%2f", "/").replace("%2F", "/");
        // Remove trailing slash if present
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        // Path traversal protection: reject paths containing ".." segments
        if (containsPathTraversal(path)) {
            return null;
        }
        return path;
    }

    /**
     * Checks if a path contains directory traversal sequences.
     * Rejects ".." as a segment (e.g., "../foo", "foo/../bar", "foo/..").
     * Also rejects URL-encoded variants (%2e%2e, %2E%2E) and null bytes as defense-in-depth.
     */
    static boolean containsPathTraversal(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        // Reject null bytes which could be used to terminate strings in native code
        if (path.indexOf('\0') >= 0) {
            return true;
        }
        // Check both the raw path and a URL-decoded version for ".." segments
        // to catch double-encoding attacks (%252e%252e -> %2e%2e -> ..)
        if (containsDotDotSegment(path)) {
            return true;
        }
        try {
            String decoded = java.net.URLDecoder.decode(path, java.nio.charset.StandardCharsets.UTF_8);
            if (!decoded.equals(path) && (containsDotDotSegment(decoded) || decoded.indexOf('\0') >= 0)) {
                return true;
            }
        } catch (IllegalArgumentException e) {
            // Malformed URL encoding — reject as suspicious
            return true;
        }
        return false;
    }

    private static boolean containsDotDotSegment(String path) {
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private void writeResponse(
            FormatResponse formatResponse, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        switch (formatResponse) {
            case ContentResponse content -> writeContentResponse(content, request, response);
            case NotFoundResponse notFound -> sendError(
                    response, HttpServletResponse.SC_NOT_FOUND, notFound.message());
            case ErrorResponse error -> sendError(response, error.statusCode(), error.message());
            case ErrorResponseWithHeaders errorWithHeaders -> writeErrorWithHeaders(errorWithHeaders, response);
            case CreatedResponse created -> writeCreatedResponse(created, response);
            case EmptyResponse empty -> {
                response.setStatus(empty.statusCode());
                empty.headers().forEach(response::setHeader);
            }
            case RedirectResponse redirect -> {
                String location = redirect.location();
                // Prevent unsafe redirects: block javascript:, data:, and protocol-relative URLs
                if (location == null || location.startsWith("javascript:") || location.startsWith("data:")
                        || location.startsWith("//")) {
                    sendError(response, HttpServletResponse.SC_BAD_REQUEST, "Invalid redirect location");
                } else {
                    response.sendRedirect(location);
                }
            }
        }
    }

    /**
     * Reports whether a response body is worth compressing on the wire — i.e. whether it is
     * one of the text-ish media types the servlet container will gzip. Mirrors the default
     * {@code server.compression.mime-types} set.
     */
    static boolean isCompressibleContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String type = contentType.toLowerCase(java.util.Locale.ROOT);
        int separator = type.indexOf(';');
        if (separator >= 0) {
            type = type.substring(0, separator);
        }
        type = type.trim();
        return type.startsWith("text/")
                || type.equals("application/json")
                || type.endsWith("+json")
                || type.equals("application/xml")
                || type.endsWith("+xml")
                || type.equals("application/javascript");
    }

    private void writeContentResponse(
            ContentResponse content, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);

        if (content.contentType() != null) {
            response.setContentType(content.contentType());
        }
        if (content.contentLength() >= 0) {
            response.setContentLengthLong(content.contentLength());
        }

        // Set checksum headers
        Map<String, String> checksums = content.checksums();
        if (checksums != null) {
            if (checksums.containsKey("sha1")) {
                // Tomcat refuses to gzip a response that carries a *strong* ETag, because
                // compressing would change the byte-for-byte representation the strong
                // validator promises. Text metadata (npm packuments, PyPI indexes, POMs)
                // is exactly what benefits most from compression, so those get a weak
                // validator instead — still usable for If-None-Match revalidation, but no
                // longer a barrier to transfer encoding. Binary artifacts keep the strong
                // ETag; they are already compressed and are not in Tomcat's
                // compressible-mime-type list anyway. (GitHub #1)
                String etag = "\"%s\"".formatted(checksums.get("sha1"));
                response.setHeader("ETag", isCompressibleContentType(content.contentType()) ? "W/" + etag : etag);
                response.setHeader("X-Checksum-Sha1", checksums.get("sha1"));
            }
            if (checksums.containsKey("md5")) {
                response.setHeader("X-Checksum-Md5", checksums.get("md5"));
            }
            if (checksums.containsKey("sha256")) {
                response.setHeader("X-Checksum-Sha256", checksums.get("sha256"));
            }
        }

        // Set additional headers
        Map<String, String> headers = content.headers();
        if (headers != null) {
            headers.forEach(response::setHeader);
        }

        // For HEAD requests, don't write the body
        if ("HEAD".equalsIgnoreCase(request.getMethod())) {
            return;
        }

        Optional<ByteRange> range = requestedRange(content, request);
        if (range.isPresent()) {
            writeRange(content, range.get(), response);
            return;
        }

        // Stream the content
        try (var inputStream = content.content()) {
            if (inputStream != null) {
                OutputStream out = response.getOutputStream();
                inputStream.transferTo(out);
                out.flush();
            }
        }
    }

    /**
     * The part of the content the client wants. A format offers this by setting
     * {@code Accept-Ranges: bytes} on its response; for all others the header is ignored,
     * and the client gets the whole file.
     */
    private static Optional<ByteRange> requestedRange(ContentResponse content, HttpServletRequest request) {
        Map<String, String> headers = content.headers();
        if (headers == null || !"bytes".equals(headers.get("Accept-Ranges")) || content.contentLength() < 0) {
            return Optional.empty();
        }
        // "Only if it is still the same file": a client that continues a download.
        String condition = request.getHeader("If-Range");
        if (condition != null && !condition.equals(headers.get("ETag"))) {
            return Optional.empty();
        }
        return ByteRange.parse(request.getHeader("Range"), content.contentLength());
    }

    private static void writeRange(ContentResponse content, ByteRange range, HttpServletResponse response)
            throws IOException {
        try (var inputStream = content.content()) {
            response.setHeader("Content-Range", range.contentRange(content.contentLength()));
            if (!range.isSatisfiable()) {
                response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
                response.setContentLengthLong(0);
                return;
            }
            response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
            response.setContentLengthLong(range.length());
            inputStream.skipNBytes(range.first());
            OutputStream out = response.getOutputStream();
            byte[] buffer = new byte[8192];
            long left = range.length();
            int count;
            while (left > 0 && (count = inputStream.read(buffer, 0, (int) Math.min(buffer.length, left))) != -1) {
                out.write(buffer, 0, count);
                left -= count;
            }
            out.flush();
        }
    }

    private static void closeContent(FormatResponse formatResponse) {
        if (formatResponse instanceof ContentResponse content && content.content() != null) {
            try {
                content.content().close();
            } catch (IOException e) {
                log.debug("Failed to close served content: {}", e.getMessage());
            }
        }
    }

    private void writeCreatedResponse(CreatedResponse created, HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_CREATED);
        if (created.path() != null) {
            response.setHeader("Location", created.path());
        }
        Map<String, String> headers = created.headers();
        if (headers != null) {
            headers.forEach(response::setHeader);
        }
    }

    private void writeErrorWithHeaders(ErrorResponseWithHeaders error, HttpServletResponse response)
            throws IOException {
        error.headers().forEach(response::setHeader);
        if (error.body() != null) {
            response.setStatus(error.statusCode());
            response.setContentType(error.headers().getOrDefault("Content-Type", "application/json"));
            // Not through getWriter(), which would add a charset to the content type: Maven
            // recognizes an RFC 9457 problem only by the bare "application/problem+json".
            byte[] body = error.body().getBytes(StandardCharsets.UTF_8);
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
            response.getOutputStream().flush();
        } else {
            response.sendError(error.statusCode(), error.message());
        }
    }

    private void sendError(HttpServletResponse response, int status, String message) throws IOException {
        response.sendError(status, message);
    }

    /**
     * Writes the repository firewall's 403.
     *
     * <p>Not {@code response.sendError}: that hands the response to the
     * container's error page machinery, which replaces the body with HTML. The
     * whole point of this response is the body — a developer staring at a failed
     * {@code mvn package} has to be able to read why — so the status, headers and
     * body are written directly. Shape is chosen from {@code Accept}: JSON for
     * clients that asked for it (npm prints {@code body.error} verbatim), aligned
     * plain text otherwise.
     *
     * @param context names the group the client actually asked, when the artifact was
     *     resolved through one, because the developer
     *     reading it has {@code my-group} in their settings.xml and has never
     *     heard of the member the verdict is about.
     */
    private void writeFirewallBlockResponse(
            HttpServletRequest request,
            HttpServletResponse response,
            FirewallEvaluation verdict,
            FirewallBlockResponse.Context context)
            throws IOException {
        FirewallEvaluation told = verdict.toldTo(caller::mayKnow, context.viaRepository());
        // npm shows the reason only if it is JSON, but does not ask for JSON when it publishes.
        boolean json = FirewallBlockResponse.prefersJson(request.getHeader("Accept"))
                || context.upload() && String.valueOf(verdict.componentKey()).startsWith("pkg:npm/");
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(FirewallBlockResponse.contentType(json));
        FirewallBlockResponse.headers(told, context).forEach(response::setHeader);
        String body = FirewallBlockResponse.body(told, json, context);
        // HEAD carries the headers but no body, same as any other response.
        if (!"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.getWriter().write(body);
            response.getWriter().flush();
        }
        log.info("Repository firewall denied {}: {}",
                verdict.path(), FirewallBlockResponse.summary(verdict, context));
    }

    /**
     * The base URL to build the block body's exemption link from, as this request
     * saw it.
     *
     * <p>Only used when {@code megarepo.firewall.block.base-url} is not pinned.
     * Behind a proxy that rewrites {@code Host} this is wrong, which is exactly why
     * the property exists — but for a plain deployment it is right and needs no
     * configuration, and a link that is occasionally host-wrong still beats no link
     * at all.
     */
    public static String externalBaseUrl(HttpServletRequest request) {
        try {
            StringBuilder base = new StringBuilder()
                    .append(request.getScheme()).append("://").append(request.getServerName());
            int port = request.getServerPort();
            boolean defaultPort = ("http".equals(request.getScheme()) && port == 80)
                    || ("https".equals(request.getScheme()) && port == 443);
            if (!defaultPort && port > 0) {
                base.append(':').append(port);
            }
            String contextPath = request.getContextPath();
            if (contextPath != null && !contextPath.isBlank() && !"/".equals(contextPath)) {
                base.append(contextPath);
            }
            return base.toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private void writeNvdBlockResponse(
            HttpServletResponse response, de.bsnsoft.megarepo.repository.nvd.NvdFirewallService.CheckResult result)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setHeader("X-NVD-Firewall", "blocked");
        StringBuilder json = new StringBuilder();
        json.append("{\"error\":\"NVD_FIREWALL_BLOCKED\",")
                .append("\"message\":\"Download blocked — component has known vulnerabilities above the configured CVSS threshold.\",")
                .append("\"maxCvssScore\":").append(result.maxScore()).append(",")
                .append("\"vulnerabilities\":[");
        var cves = result.vulnerabilities();
        for (int i = 0; i < cves.size(); i++) {
            var c = cves.get(i);
            if (i > 0) json.append(",");
            json.append("{\"cveId\":").append(jsonString(c.cveId())).append(",")
                    .append("\"cvssScore\":").append(c.cvssScore()).append(",")
                    .append("\"severity\":").append(jsonString(c.severity())).append(",")
                    .append("\"description\":").append(jsonString(c.description())).append("}");
        }
        json.append("]}");
        response.getWriter().write(json.toString());
        response.getWriter().flush();
    }

    private static String jsonString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    private static boolean isAuthenticated() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    /**
     * The repository the client addressed: the group, when a request to one is answered by its
     * member {@code repo}.
     */
    public static String requestedRepository(HttpServletRequest request, RepositoryConfig repo) {
        String uri = request == null ? null : request.getRequestURI();
        int start = uri == null ? -1 : uri.indexOf("/repository/");
        if (start < 0) {
            return repo.name();
        }
        String name = uri.substring(start + "/repository/".length());
        int end = name.indexOf('/');
        return end < 0 ? name : name.substring(0, end);
    }

    public static String currentUser(HttpServletRequest request) {
        var principal = request.getUserPrincipal();
        if (principal != null) {
            return principal.getName();
        }
        return "anonymous";
    }

    /**
     * The address of the client. Behind a trusted reverse proxy that is already taken from
     * {@code X-Forwarded-For}; never read that header here, anybody can send it.
     */
    public static String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
