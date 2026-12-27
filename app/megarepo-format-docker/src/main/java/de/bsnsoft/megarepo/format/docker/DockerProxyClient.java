package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import de.bsnsoft.megarepo.repository.proxy.UpstreamPatience;
import de.bsnsoft.megarepo.repository.proxy.UpstreamRequest;
import de.bsnsoft.megarepo.repository.proxy.UpstreamTimeoutException;
import de.bsnsoft.megarepo.repository.proxy.UpstreamTooSlowException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTTP client for proxying Docker registry requests to upstream registries (e.g. Docker Hub).
 *
 * <p>Handles the login of the registry protocol:
 * <ol>
 *   <li>The registry answers 401 with {@code WWW-Authenticate: Bearer realm=...,service=...,scope=...}</li>
 *   <li>GET a token from the realm URL, with the credentials of the repository if it has any</li>
 *   <li>Repeat the original request with the token</li>
 * </ol>
 * A registry that asks for {@code Basic} instead gets the credentials directly.
 *
 * <p><b>Where the credentials go.</b> They were entered for the upstream of the repository and
 * are sent to that server only, whatever it redirects to. The one exception is the token
 * server, which can be a different host: it gets them if it is the one of Docker Hub or
 * listed in {@code megarepo.docker.proxy.token-servers}. For any other host the token is
 * requested without credentials. Tokens are for the registry and do not follow redirects
 * either; layers are usually delivered by a CDN, which does not need them.
 */
@Component
public class DockerProxyClient {

    private static final Logger log = LoggerFactory.getLogger(DockerProxyClient.class);

    private static final int MAX_REDIRECTS = 5;
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private static final Pattern CHALLENGE_PARAMETER = Pattern.compile("(\\w+)\\s*=\\s*(?:\"([^\"]*)\"|([^\\s,\"]+))");

    private final RemoteHttpClient remoteHttpClient;
    private final UpstreamAvailability availability;
    private final Duration readTimeout;
    private final String userAgent;
    private final Map<String, String> tokenServers = new HashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** The {@code Authorization} header that worked last, so that not every request starts with a 401. */
    private final Map<LoginKey, Login> logins = new ConcurrentHashMap<>();

    private record LoginKey(UUID repositoryId, DockerUpstream upstream, String image) {}

    private record Login(String authorization, Instant expiresAt) {
        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    public DockerProxyClient(
            RemoteHttpClient remoteHttpClient,
            UpstreamAvailability availability,
            @Value("${megarepo.proxy.read-timeout:30s}") Duration readTimeout,
            @Value("${megarepo.proxy.user-agent:MegaRepo/1.0}") String userAgent,
            DockerProperties properties) {
        this.remoteHttpClient = remoteHttpClient;
        this.availability = availability;
        this.readTimeout = readTimeout;
        this.userAgent = userAgent;
        DockerUpstream.DOCKER_HUB_HOSTS.forEach(host -> this.tokenServers.put(host, "auth.docker.io"));
        for (String entry : properties.proxy().tokenServers()) {
            String[] hosts = entry.trim().toLowerCase(Locale.ROOT).split("=", -1);
            if (hosts.length != 2 || hosts[0].isBlank() || hosts[1].isBlank()) {
                throw new IllegalArgumentException("megarepo.docker.proxy.token-servers: expected "
                        + "'registry-host=token-server-host', got '" + entry + "'");
            }
            this.tokenServers.put(hosts[0].trim(), hosts[1].trim());
        }
    }

    /**
     * Sends a request to the upstream registry of a proxy repository, unless that did not answer
     * a moment ago. A group in a hurry ({@link UpstreamPatience}) does not wait long either.
     *
     * @param method {@code GET} or {@code HEAD}
     * @param image  the name of the image at the upstream, which is what the login is for
     * @param path   path and query below the upstream URL, e.g. {@code /v2/library/nginx/manifests/latest}
     * @return the answer of the upstream, whatever its status; the caller closes it
     * @throws UpstreamLoginException if the upstream does not accept the credentials of the repository
     * @throws IOException            if there is no answer
     */
    public UpstreamResponse send(
            String method, RepositoryConfig repo, String image, String path, Map<String, String> headers)
            throws IOException {
        var answer = new AtomicReference<UpstreamResponse>();
        try {
            availability.ask(repo, () -> {
                answer.set(sendNow(method, repo, image, path, headers));
                return null;
            });
        } catch (UpstreamLoginException e) {
            availability.health().failed(repo.id(), "does not accept the credentials stored for this repository");
            throw e;
        } catch (UpstreamRateLimitException e) {
            availability.health().failed(repo.id(), "refuses more requests for now, its rate limit is reached");
            throw e;
        }
        // Docker Hub answers 401 for images that do not exist, whoever asks. Credentials it
        // really refuses end in an UpstreamLoginException.
        if (answer.get().status() != 401) {
            availability.health().answered(repo.id(), answer.get().status());
        }
        return answer.get();
    }

    private UpstreamResponse sendNow(
            String method, RepositoryConfig repo, String image, String path, Map<String, String> headers)
            throws IOException {
        DockerUpstream upstream = DockerUpstream.of(repo);
        URI registry = upstream.uri();
        URI target = toUri(upstream.url() + path);
        LoginKey key = new LoginKey(repo.id(), upstream, image);

        Login login = logins.get(key);
        String authorization = login == null || login.isExpired() ? null : login.authorization();
        var response = exchange(method, target, registry, authorization, headers, upstream);
        if (response.status() == 401 && sameServer(response.uri(), registry)) {
            response.close();
            logins.remove(key);
            Login fresh = login(response.headers("WWW-Authenticate"), upstream, image);
            if (fresh == null) {
                return new UpstreamResponse(response, InputStream.nullInputStream());
            }
            response = exchange(method, target, registry, fresh.authorization(), headers, upstream);
            if (response.status() == 401 && fresh.authorization().startsWith("Basic ")) {
                response.close();
                throw new UpstreamLoginException(registry.getHost());
            }
            if (response.status() != 401) {
                logins.values().removeIf(Login::isExpired);
                logins.put(key, fresh);
            }
        }
        return new UpstreamResponse(response, new TimedInputStream(response.body(), readTimeout, target.getHost()));
    }

    // ---- Login ----

    /** @return {@code null} if there is no way to log in */
    private Login login(List<String> challenges, DockerUpstream upstream, String image) throws IOException {
        for (String challenge : challenges) {
            if (challenge.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return fetchToken(parameters(challenge.substring(7)), upstream, image);
            }
        }
        boolean basic = challenges.stream().anyMatch(challenge -> challenge.regionMatches(true, 0, "Basic", 0, 5));
        if (basic && upstream.hasCredentials()) {
            return new Login(upstream.basicAuthorization(), Instant.now().plus(Duration.ofHours(1)));
        }
        log.debug("Upstream {} wants a login this repository has no credentials for: {}", upstream.url(), challenges);
        return null;
    }

    private Login fetchToken(Map<String, String> challenge, DockerUpstream upstream, String image) throws IOException {
        String realm = challenge.get("realm");
        if (realm == null) {
            log.warn("Upstream {} asks for a token but does not say where to get it", upstream.url());
            return null;
        }
        String scope = challenge.getOrDefault("scope", "repository:" + image + ":pull");
        String service = challenge.get("service");
        String query = (service == null ? "" : "service=" + encode(service) + "&") + "scope=" + encode(scope);
        URI tokenServer = toUri(realm + (realm.contains("?") ? "&" : "?") + query);

        String authorization = null;
        if (upstream.hasCredentials()) {
            if (mayReceiveCredentials(tokenServer, upstream.uri())) {
                authorization = upstream.basicAuthorization();
            } else {
                log.warn("The registry {} sends clients to the token server {}, which is another host. The "
                                + "credentials of the repository were not sent there. If this is the right token "
                                + "server, add '{}={}' to megarepo.docker.proxy.token-servers.",
                        upstream.url(), tokenServer.getHost(), hostAndPort(upstream.uri()), hostAndPort(tokenServer));
            }
        }

        var response = exchange("GET", tokenServer, tokenServer, authorization, Map.of(), upstream);
        try (InputStream body = new TimedInputStream(response.body(), readTimeout, tokenServer.getHost())) {
            if (response.status() == 429) {
                throw new UpstreamRateLimitException(
                        tokenServer.getHost(), response.header("Retry-After").orElse(null));
            }
            if (authorization != null && (response.status() == 401 || response.status() == 403)) {
                throw new UpstreamLoginException(tokenServer.getHost());
            }
            if (response.status() != 200) {
                log.warn("Token server {} answered with status {}", tokenServer.getHost(), response.status());
                return null;
            }
            JsonNode answer = objectMapper.readTree(body);
            // Docker Hub returns "token", some registries return "access_token"
            String token = answer.path("token").asText(answer.path("access_token").asText(""));
            if (token.isEmpty()) {
                log.warn("Token server {} returned no token", tokenServer.getHost());
                return null;
            }
            // 60 seconds is what the protocol says if the server does not. The margin covers slow clocks.
            long lifetime = Math.max(0, answer.path("expires_in").asLong(60) - 20);
            return new Login("Bearer " + token, Instant.now().plusSeconds(lifetime));
        }
    }

    private boolean mayReceiveCredentials(URI tokenServer, URI registry) {
        return sameServer(tokenServer, registry)
                || "https".equalsIgnoreCase(tokenServer.getScheme())
                        && hostAndPort(tokenServer).equals(tokenServers.get(hostAndPort(registry)));
    }

    private static Map<String, String> parameters(String challenge) {
        Map<String, String> parameters = new HashMap<>();
        Matcher matcher = CHALLENGE_PARAMETER.matcher(challenge);
        while (matcher.find()) {
            String value = matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
            parameters.put(matcher.group(1).toLowerCase(Locale.ROOT), value);
        }
        return parameters;
    }

    // ---- HTTP ----

    /**
     * Sends a request and follows redirects.
     *
     * @param home          the only server that gets the {@code Authorization} header
     * @param authorization {@code null} for none
     */
    private de.bsnsoft.megarepo.repository.proxy.UpstreamResponse exchange(
            String method,
            URI target,
            URI home,
            String authorization,
            Map<String, String> headers,
            DockerUpstream upstream)
            throws IOException {
        Optional<Duration> patience = UpstreamPatience.limit().filter(limit -> limit.compareTo(readTimeout) < 0);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            var requestHeaders = new HashMap<>(headers);
            requestHeaders.put("User-Agent", userAgent);
            if (authorization != null && sameServer(target, home)) {
                requestHeaders.put("Authorization", authorization);
            }
            var response = exchange(new UpstreamRequest(
                    method, target, requestHeaders, patience.orElse(readTimeout), httpProxyOf(upstream)), patience);
            String location = response.header("Location").orElse(null);
            if (!REDIRECTS.contains(response.status()) || location == null) {
                return response;
            }
            response.close();
            URI next = target.resolve(toUri(location));
            if ("https".equalsIgnoreCase(target.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
                throw new IOException("Refused a redirect from https to " + next.getScheme() + ": " + next.getHost());
            }
            target = next;
        }
        throw new IOException("More than " + MAX_REDIRECTS + " redirects, starting at " + home.getHost());
    }

    private de.bsnsoft.megarepo.repository.proxy.UpstreamResponse exchange(
            UpstreamRequest request, Optional<Duration> patience) throws IOException {
        try {
            return remoteHttpClient.upstreamHttpClient().exchange(request);
        } catch (HttpConnectTimeoutException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            String message = "%s did not answer within %d ms"
                    .formatted(request.uri().getHost(), request.timeout().toMillis());
            throw patience.isPresent()
                    ? new UpstreamTooSlowException(message, e)
                    : new UpstreamTimeoutException(message, e);
        }
    }

    private static RemoteHttpClient.HttpProxyConfig httpProxyOf(DockerUpstream upstream) {
        DockerUpstream.HttpProxy own = upstream.httpProxy();
        return own == null
                ? null
                : new RemoteHttpClient.HttpProxyConfig(own.host(), own.port(), own.username(), own.password());
    }

    static String basicAuthorization(String username, String password) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static URI toUri(String url) throws IOException {
        try {
            return URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IOException("Upstream uses an invalid URL", e);
        }
    }

    static boolean sameServer(URI one, URI other) {
        return one.getHost() != null
                && one.getScheme().equalsIgnoreCase(other.getScheme())
                && hostAndPort(one).equals(hostAndPort(other));
    }

    private static String hostAndPort(URI uri) {
        String host = String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
        boolean defaultPort = uri.getPort() == -1
                || uri.getPort() == ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
        return defaultPort ? host : host + ":" + uri.getPort();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** The upstream or its token server refuses the credentials stored in the repository. */
    public static final class UpstreamLoginException extends IOException {
        UpstreamLoginException(String host) {
            super(host + " does not accept the credentials stored for this repository");
        }
    }

    /** Too many requests; {@code retryAfter} is the header of that name, or {@code null}. */
    public static final class UpstreamRateLimitException extends IOException {
        private final String retryAfter;

        UpstreamRateLimitException(String host, String retryAfter) {
            super("The rate limit of " + host + " is reached");
            this.retryAfter = retryAfter;
        }

        String retryAfter() {
            return retryAfter;
        }
    }

    /** The answer of the upstream. */
    public record UpstreamResponse(
            de.bsnsoft.megarepo.repository.proxy.UpstreamResponse response, InputStream body) implements AutoCloseable {

        int status() {
            return response.status();
        }

        /** @return the header, or {@code null} */
        String header(String name) {
            return response.header(name).orElse(null);
        }

        long contentLength() {
            return response.contentLength();
        }

        @Override
        public void close() throws IOException {
            body.close();
        }
    }
}
