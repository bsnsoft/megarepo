package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.validation.UrlSsrfValidator;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamHealth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
    private final UpstreamHealth upstreamHealth;
    private final Duration readTimeout;
    private final String userAgent;
    private final Map<String, String> tokenServers = new HashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** The {@code Authorization} header that worked last, so that not every request starts with a 401. */
    private final Map<LoginKey, Login> logins = new ConcurrentHashMap<>();

    private final Map<DockerUpstream.HttpProxy, Client> clientsWithOwnProxy = new ConcurrentHashMap<>();
    private volatile HttpClient sharedClient;
    private volatile Client defaultClient;

    private record LoginKey(UUID repositoryId, DockerUpstream upstream, String image) {}

    private record Login(String authorization, Instant expiresAt) {
        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    /**
     * @param proxyAuthorization the login for the forward proxy, {@code null} if it needs none.
     *     An {@link Authenticator} is the usual way, but with one the JDK client silently drops
     *     every {@code Authorization} header set by the caller, and with it our login at the
     *     registry. The JDK sends {@code Proxy-*} headers to the proxy only.
     */
    private record Client(HttpClient http, String proxyAuthorization) {}

    public DockerProxyClient(
            RemoteHttpClient remoteHttpClient,
            UpstreamHealth upstreamHealth,
            @Value("${megarepo.proxy.read-timeout:30s}") Duration readTimeout,
            @Value("${megarepo.proxy.user-agent:MegaRepo/1.0}") String userAgent,
            DockerProperties properties) {
        this.remoteHttpClient = remoteHttpClient;
        this.upstreamHealth = upstreamHealth;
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
     * Sends a request to the upstream registry of a proxy repository.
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
        UpstreamResponse response;
        try {
            response = sendWithLogin(method, repo, image, path, headers);
        } catch (UpstreamLoginException e) {
            upstreamHealth.failed(repo.id(), "does not accept the credentials stored for this repository");
            throw e;
        } catch (UpstreamRateLimitException e) {
            upstreamHealth.failed(repo.id(), "refuses more requests for now, its rate limit is reached");
            throw e;
        } catch (IOException e) {
            upstreamHealth.failed(repo.id(), e);
            throw e;
        }
        // Docker Hub answers 401 for images that do not exist, whoever asks. Credentials it
        // really refuses end in an UpstreamLoginException.
        if (response.status() != 401) {
            upstreamHealth.answered(repo.id(), response.status());
        }
        return response;
    }

    private UpstreamResponse sendWithLogin(
            String method, RepositoryConfig repo, String image, String path, Map<String, String> headers)
            throws IOException {
        DockerUpstream upstream = DockerUpstream.of(repo);
        URI registry = upstream.uri();
        URI target = toUri(upstream.url() + path);
        LoginKey key = new LoginKey(repo.id(), upstream, image);

        Login login = logins.get(key);
        String authorization = login == null || login.isExpired() ? null : login.authorization();
        HttpResponse<InputStream> response = exchange(method, target, registry, authorization, headers, upstream);
        if (response.statusCode() == 401 && sameServer(response.uri(), registry)) {
            bodyOf(response).close();
            logins.remove(key);
            Login fresh = login(response.headers().allValues("WWW-Authenticate"), upstream, image);
            if (fresh == null) {
                return new UpstreamResponse(response, InputStream.nullInputStream());
            }
            response = exchange(method, target, registry, fresh.authorization(), headers, upstream);
            if (response.statusCode() == 401 && fresh.authorization().startsWith("Basic ")) {
                bodyOf(response).close();
                throw new UpstreamLoginException(registry.getHost());
            }
            if (response.statusCode() != 401) {
                logins.values().removeIf(Login::isExpired);
                logins.put(key, fresh);
            }
        }
        return new UpstreamResponse(response, new TimedInputStream(bodyOf(response), readTimeout, target.getHost()));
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

        HttpResponse<InputStream> response =
                exchange("GET", tokenServer, tokenServer, authorization, Map.of(), upstream);
        try (InputStream body = new TimedInputStream(bodyOf(response), readTimeout, tokenServer.getHost())) {
            if (response.statusCode() == 429) {
                throw new UpstreamRateLimitException(
                        tokenServer.getHost(), response.headers().firstValue("Retry-After").orElse(null));
            }
            if (authorization != null && (response.statusCode() == 401 || response.statusCode() == 403)) {
                throw new UpstreamLoginException(tokenServer.getHost());
            }
            if (response.statusCode() != 200) {
                log.warn("Token server {} answered with status {}", tokenServer.getHost(), response.statusCode());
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
    private HttpResponse<InputStream> exchange(
            String method,
            URI target,
            URI home,
            String authorization,
            Map<String, String> headers,
            DockerUpstream upstream)
            throws IOException {
        Client client = clientFor(upstream);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            requireAllowedTarget(target, client.http());
            var request = HttpRequest.newBuilder(target)
                    .method(method, HttpRequest.BodyPublishers.noBody())
                    .header("User-Agent", userAgent)
                    .timeout(readTimeout);
            headers.forEach(request::header);
            if (authorization != null && sameServer(target, home)) {
                request.header("Authorization", authorization);
            }
            if (client.proxyAuthorization() != null) {
                request.header("Proxy-Authorization", client.proxyAuthorization());
            }

            HttpResponse<InputStream> response = send(client.http(), request.build());
            if (response.statusCode() == 407) {
                bodyOf(response).close();
                throw new IOException("The HTTP proxy does not accept its login (status 407)");
            }
            String location = response.headers().firstValue("Location").orElse(null);
            if (!REDIRECTS.contains(response.statusCode()) || location == null) {
                return response;
            }
            bodyOf(response).close();
            URI next = target.resolve(toUri(location));
            if ("https".equalsIgnoreCase(target.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
                throw new IOException("Refused a redirect from https to " + next.getScheme() + ": " + next.getHost());
            }
            target = next;
        }
        throw new IOException("More than " + MAX_REDIRECTS + " redirects, starting at " + home.getHost());
    }

    private static HttpResponse<InputStream> send(HttpClient client, HttpRequest request) throws IOException {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Docker proxy request interrupted: " + request.uri().getHost(), e);
        }
    }

    /** The body is {@code null} when the forward proxy refuses to open a connection. */
    private static InputStream bodyOf(HttpResponse<InputStream> response) {
        return response.body() == null ? InputStream.nullInputStream() : response.body();
    }

    /**
     * A copy of the client all proxy repositories use, so that the outbound proxy applies to
     * Docker as well. It does not follow redirects: that is up to {@link #exchange}, which
     * knows where the credentials may go.
     */
    private Client clientFor(DockerUpstream upstream) {
        if (upstream.httpProxy() != null) {
            return clientsWithOwnProxy.computeIfAbsent(upstream.httpProxy(), proxy -> buildClient(
                    ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())),
                    proxy.username() == null || proxy.password() == null
                            ? null
                            : basicAuthorization(proxy.username(), proxy.password())));
        }
        // Asked every time, because it is replaced when the proxy settings are changed in the UI.
        HttpClient shared = remoteHttpClient.upstreamHttpClient();
        if (shared != sharedClient) {
            synchronized (this) {
                defaultClient = buildClient(shared.proxy().orElse(null), proxyLogin(shared));
                sharedClient = shared;
            }
        }
        return defaultClient;
    }

    private Client buildClient(ProxySelector proxy, String proxyAuthorization) {
        HttpClient shared = remoteHttpClient.upstreamHttpClient();
        var builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .sslContext(shared.sslContext())
                .version(shared.version());
        shared.connectTimeout().ifPresent(builder::connectTimeout);
        if (proxy != null) {
            builder.proxy(proxy);
        }
        return new Client(builder.build(), proxyAuthorization);
    }

    private static String proxyLogin(HttpClient client) {
        PasswordAuthentication login = client.authenticator()
                .map(authenticator -> authenticator.requestPasswordAuthenticationInstance(
                        null, null, 0, "http", null, "basic", null, Authenticator.RequestorType.PROXY))
                .orElse(null);
        return login == null ? null : basicAuthorization(login.getUserName(), new String(login.getPassword()));
    }

    static String basicAuthorization(String username, String password) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Refuses internal addresses, for every single hop. Behind a forward proxy it is often the
     * proxy alone that can resolve public names. An address MegaRepo does not know is one it
     * does not connect to, so there is nothing to refuse then.
     */
    private static void requireAllowedTarget(URI target, HttpClient client) throws IOException {
        if (target.getHost() != null && goesThroughProxy(target, client)) {
            try {
                InetAddress.getAllByName(target.getHost());
            } catch (UnknownHostException e) {
                return;
            }
        }
        try {
            UrlSsrfValidator.validateUrlNotInternal(target.toString());
        } catch (ValidationException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private static boolean goesThroughProxy(URI target, HttpClient client) {
        ProxySelector selector = client.proxy().orElseGet(ProxySelector::getDefault);
        return selector != null
                && selector.select(target).stream().noneMatch(proxy -> proxy.type() == Proxy.Type.DIRECT);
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
    public record UpstreamResponse(HttpResponse<?> response, InputStream body) implements AutoCloseable {

        int status() {
            return response.statusCode();
        }

        /** @return the header, or {@code null} */
        String header(String name) {
            return response.headers().firstValue(name).orElse(null);
        }

        long contentLength() {
            return response.headers().firstValueAsLong("Content-Length").orElse(-1);
        }

        @Override
        public void close() throws IOException {
            body.close();
        }
    }
}
