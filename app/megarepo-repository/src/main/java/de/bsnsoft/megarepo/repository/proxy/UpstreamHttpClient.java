package de.bsnsoft.megarepo.repository.proxy;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * An HTTP client for upstreams that can log in at the upstream and at a forward proxy at
 * the same time, and gives each of them its own password only.
 *
 * <ul>
 *   <li>The usual way to log in at a proxy is an {@link Authenticator}. As soon as the JDK
 *       client has one, it silently drops every {@code Authorization} header set by the
 *       caller, and with it the login at the upstream. So the client underneath has none,
 *       and the proxy gets its {@code Proxy-Authorization} header from here.
 *   <li>Redirects are followed here as well. The login stays with the server the request was
 *       made for, see {@link #isSameServer}. What the JDK does depends on its version: older
 *       ones take the header along to any server, newer ones drop it even on the step from
 *       http to https on the same host.
 * </ul>
 */
final class UpstreamHttpClient extends HttpClient {

    private static final int MAX_REDIRECTS = 5;
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);

    private final HttpClient http;
    private final ProxyLogin proxyLogin;

    /** Answers only a proxy that asks, never a server. */
    static final class ProxyLogin extends Authenticator {

        private final String username;
        private final char[] password;

        ProxyLogin(String username, String password) {
            this.username = username;
            this.password = password.toCharArray();
        }

        @Override
        protected PasswordAuthentication getPasswordAuthentication() {
            return authFor(getRequestorType());
        }

        PasswordAuthentication authFor(RequestorType type) {
            return type == RequestorType.PROXY ? new PasswordAuthentication(username, password.clone()) : null;
        }

        private String header() {
            String login = username + ":" + new String(password);
            // Latin-1 is what the JDK sent for passwords with umlauts, and what existing
            // installations work with. It cannot express everything.
            Charset charset = StandardCharsets.ISO_8859_1.newEncoder().canEncode(login)
                    ? StandardCharsets.ISO_8859_1
                    : StandardCharsets.UTF_8;
            return "Basic " + Base64.getEncoder().encodeToString(login.getBytes(charset));
        }
    }

    /**
     * @param builder    everything but redirects and the login
     * @param proxyLogin {@code null} if the proxy wants none, or if there is none
     */
    UpstreamHttpClient(HttpClient.Builder builder, ProxyLogin proxyLogin) {
        this.http = builder.followRedirects(Redirect.NEVER).build();
        this.proxyLogin = proxyLogin;
    }

    /**
     * Sends the request and follows redirects as {@link Redirect#NORMAL} does, so not from
     * https to http. A redirect it does not follow is returned, without its body.
     */
    @Override
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> bodyHandler)
            throws IOException, InterruptedException {
        URI target = request.uri();
        for (int redirects = 0; ; redirects++) {
            HttpResponse<T> response = http.send(requestTo(target, request), info ->
                    isRedirect(info.statusCode(), info.headers().firstValue("Location"))
                            ? HttpResponse.BodySubscribers.replacing(null)
                            : bodyHandler.apply(info));
            Optional<String> location = response.headers().firstValue("Location");
            if (!isRedirect(response.statusCode(), location) || redirects == MAX_REDIRECTS || !isRead(request)) {
                return response;
            }
            URI next = resolve(target, location.get());
            if (!"https".equalsIgnoreCase(next.getScheme())
                    && ("https".equalsIgnoreCase(target.getScheme()) || !"http".equalsIgnoreCase(next.getScheme()))) {
                return response;
            }
            target = next;
        }
    }

    private HttpRequest requestTo(URI target, HttpRequest original) {
        boolean keepLogin = isSameServer(original.uri(), target);
        var request = HttpRequest.newBuilder(
                original, (name, value) -> keepLogin || !"Authorization".equalsIgnoreCase(name)).uri(target);
        if (proxyLogin != null && goesThroughProxy(target)) {
            request.setHeader("Proxy-Authorization", proxyLogin.header());
        }
        return request.build();
    }

    private boolean goesThroughProxy(URI target) {
        ProxySelector selector = http.proxy().orElse(null);
        return selector != null
                && selector.select(target).stream().anyMatch(proxy -> proxy.type() != Proxy.Type.DIRECT);
    }

    /**
     * Whether a login meant for {@code home} may be sent to {@code target}: same scheme, host
     * and port. The step from http to https on the default ports is allowed too, because that
     * is how servers move their clients to https.
     */
    static boolean isSameServer(URI home, URI target) {
        if (home.getHost() == null || !home.getHost().equalsIgnoreCase(target.getHost())) {
            return false;
        }
        boolean same = home.getScheme().equalsIgnoreCase(target.getScheme()) && portOf(home) == portOf(target);
        boolean upgrade = "http".equalsIgnoreCase(home.getScheme()) && portOf(home) == 80
                && "https".equalsIgnoreCase(target.getScheme()) && portOf(target) == 443;
        return same || upgrade;
    }

    private static int portOf(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean isRedirect(int status, Optional<String> location) {
        return REDIRECTS.contains(status) && location.isPresent();
    }

    private static boolean isRead(HttpRequest request) {
        return "GET".equals(request.method()) || "HEAD".equals(request.method());
    }

    private static URI resolve(URI current, String location) throws IOException {
        try {
            return current.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new IOException("Upstream redirects to an invalid URL", e);
        }
    }

    /** Not needed so far. Refuses rather than sending passwords by rules other than those above. */
    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
            HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
        throw new UnsupportedOperationException("Use send");
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
            HttpRequest request,
            HttpResponse.BodyHandler<T> responseBodyHandler,
            HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
        throw new UnsupportedOperationException("Use send");
    }

    /** The login at the proxy, for callers that build a client of their own after this one. */
    @Override
    public Optional<Authenticator> authenticator() {
        return Optional.ofNullable(proxyLogin);
    }

    @Override
    public Redirect followRedirects() {
        return Redirect.NORMAL;
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
        return http.cookieHandler();
    }

    @Override
    public Optional<Duration> connectTimeout() {
        return http.connectTimeout();
    }

    @Override
    public Optional<ProxySelector> proxy() {
        return http.proxy();
    }

    @Override
    public SSLContext sslContext() {
        return http.sslContext();
    }

    @Override
    public SSLParameters sslParameters() {
        return http.sslParameters();
    }

    @Override
    public Version version() {
        return http.version();
    }

    @Override
    public Optional<Executor> executor() {
        return http.executor();
    }
}
