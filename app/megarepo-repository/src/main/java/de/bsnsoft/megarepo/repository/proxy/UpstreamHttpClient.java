package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.network.AddressNotAllowedException;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.HttpRequestRetryStrategy;
import org.apache.hc.client5.http.HttpRoute;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.auth.AuthCache;
import org.apache.hc.client5.http.auth.AuthChallenge;
import org.apache.hc.client5.http.auth.AuthScheme;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.ChallengeType;
import org.apache.hc.client5.http.auth.MalformedChallengeException;
import org.apache.hc.client5.http.auth.StandardAuthScheme;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.ChainElement;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.auth.BasicScheme;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.NoHttpResponseException;
import org.apache.hc.core5.http.message.BasicNameValuePair;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The HTTP client for everything MegaRepo fetches from other servers.
 *
 * <ul>
 *   <li><b>Every connection goes to an address that was judged.</b> The host is looked up once,
 *       {@link de.bsnsoft.megarepo.core.network.AddressPolicy} picks from what comes back, and the
 *       connection is made to exactly that address. Checking first and letting the HTTP client
 *       look the name up again would leave a gap for a DNS server that changes its answer. This
 *       is why it is not the client of the JDK, which does not let anybody in between.
 *   <li><b>So is every redirect</b>, because it is followed here, as a request of its own.
 *   <li><b>A login stays with the server it is for.</b> The one of the upstream does not follow
 *       redirects to other servers, see {@link #isSameServer}, and the one of the forward proxy
 *       is sent to the proxy only.
 *   <li><b>Settings apply at once.</b> When proxy, certificates or allowed networks change, the
 *       next request starts with fresh connections. Transfers that are running end normally.
 * </ul>
 */
public final class UpstreamHttpClient implements UpstreamHttp {

    private static final Logger log = LoggerFactory.getLogger(UpstreamHttpClient.class);

    private static final int MAX_REDIRECTS = 5;
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    /** In the context of a request: the forward proxy it takes, and whether that let it through. */
    private static final String PROXY = "megarepo.proxy";
    private static final String PASSED = "megarepo.passed";

    /** Never reached: a request occupies a thread of the web server, and there are fewer of those. */
    private static final int MAX_CONNECTIONS = 1000;

    private static final Duration IDLE = Duration.ofSeconds(30);

    /** Ends requests that take too long to be answered, and closes connections nobody uses. */
    private static final ScheduledThreadPoolExecutor TIMER = timer();

    private final OutboundNetwork network;
    private final Duration connectTimeout;
    private final Duration readTimeout;

    private volatile Pools pools;
    private final Queue<Pools> retired = new ConcurrentLinkedQueue<>();

    /**
     * @param guarded  connects to addresses the policy allows
     * @param trusting connects to any address, for forward proxies the operator has set up
     */
    private record Pools(OutboundNetwork.Settings settings, Pool guarded, Pool trusting) {}

    private record Pool(CloseableHttpClient client, PoolingHttpClientConnectionManager connections) {}

    /** @param trusted whether the operator has set it up, rather than whoever created a repository */
    private record Via(String host, int port, String username, String password, boolean trusted) {

        boolean hasLogin() {
            return username != null && !username.isBlank() && password != null && !password.isBlank();
        }
    }

    /**
     * @param connectTimeout for one connection, without the TLS handshake
     * @param readTimeout    longest silence while a body is read
     */
    public UpstreamHttpClient(OutboundNetwork network, Duration connectTimeout, Duration readTimeout) {
        this.network = network;
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
        TIMER.scheduleWithFixedDelay(this::closeIdleConnections, IDLE.toSeconds(), IDLE.toSeconds(), TimeUnit.SECONDS);
    }

    /**
     * Sends the request and follows redirects, but not from https to http. One it does not
     * follow is returned.
     */
    @Override
    public UpstreamResponse send(UpstreamRequest request) throws IOException {
        UpstreamRequest hop = request;
        for (int redirects = 0; ; redirects++) {
            UpstreamResponse response = exchange(hop);
            Optional<String> location = response.header("Location");
            if (!REDIRECTS.contains(response.status()) || location.isEmpty() || redirects == MAX_REDIRECTS) {
                return response;
            }
            URI next = resolve(hop.uri(), location.get());
            if (!"https".equalsIgnoreCase(next.getScheme())
                    && ("https".equalsIgnoreCase(hop.uri().getScheme()) || !"http".equalsIgnoreCase(next.getScheme()))) {
                return response;
            }
            response.close();
            hop = request.to(next, isSameServer(request.uri(), next));
        }
    }

    /** Sends the request and returns whatever comes back, redirects included. */
    public UpstreamResponse exchange(UpstreamRequest request) throws IOException {
        URI target = request.uri();
        String scheme = target.getScheme();
        if (target.getHost() == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new IOException("Not an http or https URL with a host name");
        }
        Pools current = pools();
        Via via = viaFor(request, current.settings());
        if (via != null) {
            current.settings().addresses().requireAllowedName(target.getHost());
        }
        Pool pool = via != null && via.trusted() ? current.trusting() : current.guarded();

        var outgoing = new HttpUriRequestBase(request.method(), withoutUserInfo(target));
        request.headers().forEach(outgoing::setHeader);
        // The deadline below is what counts. This one bounds the silence once the body has started.
        Duration silence = readTimeout.compareTo(request.timeout()) > 0 ? readTimeout : request.timeout();
        outgoing.setConfig(RequestConfig.custom()
                .setResponseTimeout(Timeout.of(silence))
                .setConnectionRequestTimeout(Timeout.of(request.timeout()))
                .setProtocolUpgradeEnabled(false)
                .build());

        var late = new AtomicBoolean();
        ScheduledFuture<?> deadline = TIMER.schedule(() -> {
            late.set(true);
            outgoing.cancel();
        }, request.timeout().toMillis(), TimeUnit.MILLISECONDS);
        try {
            HttpClientContext context = contextFor(via);
            ClassicHttpResponse response = pool.client().executeOpen(null, outgoing, context);
            if (!deadline.cancel(false) && late.get()) {
                response.close();
                throw new HttpTimeoutException("request timed out");
            }
            // The library returns the refusal of a tunnel as if the target had said it.
            if (via != null && (response.getCode() == 407 || context.getAttribute(PASSED) == null)) {
                response.close();
                throw proxyRefused(via, target, response.getCode());
            }
            return new UpstreamResponse(response.getCode(), target, headersOf(response), bodyOf(response));
        } catch (IOException e) {
            throw late.get() ? timedOut(new HttpTimeoutException("request timed out"), e) : translate(e, via, target);
        } finally {
            deadline.cancel(false);
        }
    }

    /**
     * Judges an address before it is stored, without connecting to it.
     *
     * <p>Behind a forward proxy the name is all there is to judge later on. Here a lookup is
     * worth a try: if the name is known on this side, it is for a server on this side.
     *
     * @throws AddressNotAllowedException if requests to it would be refused
     * @throws UnknownHostException       if there is no such host, and no proxy that may know better
     */
    public void check(URI target, RemoteHttpClient.HttpProxyConfig httpProxy)
            throws AddressNotAllowedException, UnknownHostException {
        OutboundNetwork.Settings settings = network.current();
        Via via = viaFor(new UpstreamRequest("GET", target, Map.of(), connectTimeout, httpProxy), settings);
        if (via == null) {
            settings.addresses().resolve(target.getHost());
            return;
        }
        settings.addresses().requireAllowedName(target.getHost());
        try {
            settings.addresses().resolve(target.getHost());
        } catch (UnknownHostException e) {
            // The proxy knows it, or nobody does.
        }
        if (!via.trusted()) {
            settings.addresses().resolve(via.host());
        }
    }

    // ---- The way to the target ----

    /** @return {@code null} for a direct connection */
    private static Via viaFor(UpstreamRequest request, OutboundNetwork.Settings settings) {
        OutboundProxy instance = settings.proxy().orElse(null);
        RemoteHttpClient.HttpProxyConfig own = request.httpProxy();
        if (own != null) {
            return new Via(
                    own.host(), own.port(), own.username(), own.password(),
                    settings.isApprovedProxy(own.host(), own.port()));
        }
        if (instance != null) {
            return instance.isBypassedFor(request.uri().getHost())
                    ? null
                    : new Via(instance.host(), instance.port(), instance.username(), instance.password(), true);
        }
        // -Dhttp.proxyHost and the like
        ProxySelector selector = ProxySelector.getDefault();
        if (selector == null) {
            return null;
        }
        return selector.select(request.uri()).stream()
                .filter(proxy -> proxy.type() == Proxy.Type.HTTP)
                .map(proxy -> (InetSocketAddress) proxy.address())
                .map(address -> new Via(address.getHostString(), address.getPort(), null, null, true))
                .findFirst()
                .orElse(null);
    }

    private static HttpClientContext contextFor(Via via) {
        HttpClientContext context = HttpClientContext.create();
        if (via == null) {
            return context;
        }
        HttpHost proxy = new HttpHost("http", via.host(), via.port());
        context.setAttribute(PROXY, proxy);
        if (via.hasLogin()) {
            var login = new UsernamePasswordCredentials(via.username(), via.password().toCharArray());
            var credentials = new BasicCredentialsProvider();
            credentials.setCredentials(new AuthScope(proxy), login);
            context.setCredentialsProvider(credentials);

            // Without being asked first. Some proxies close the connection when they ask.
            context.setAuthCache(new OneLogin(proxy, basicScheme(login, charsetFor(via.username() + via.password()))));
        }
        // A tunnel somebody else has logged in for is not for this request.
        context.setUserToken(via.hasLogin() ? via.username() + '\n' + via.password() : null);
        return context;
    }

    /** The constructor that takes a character set ignores it. Only a challenge can name one. */
    private static BasicScheme basicScheme(UsernamePasswordCredentials login, Charset charset) {
        var basic = new BasicScheme();
        try {
            basic.processChallenge(
                    new AuthChallenge(ChallengeType.PROXY, StandardAuthScheme.BASIC,
                            new BasicNameValuePair("charset", charset.name())),
                    null);
        } catch (MalformedChallengeException e) {
            throw new IllegalStateException(e);
        }
        basic.initPreemptive(login);
        return basic;
    }

    /** The cache of the library keeps a copy without the character set. */
    private record OneLogin(HttpHost proxy, BasicScheme login) implements AuthCache {

        @Override
        public AuthScheme get(HttpHost host) {
            return proxy.equals(host) ? login : null;
        }

        @Override
        public void put(HttpHost host, AuthScheme scheme) {
            // Lives for one request.
        }

        @Override
        public void remove(HttpHost host) {
            // Lives for one request.
        }

        @Override
        public void clear() {
            // Lives for one request.
        }
    }

    /**
     * Latin-1 is what earlier versions sent for passwords with umlauts, and what existing
     * installations work with. It cannot express everything.
     */
    static Charset charsetFor(String login) {
        return StandardCharsets.ISO_8859_1.newEncoder().canEncode(login)
                ? StandardCharsets.ISO_8859_1
                : StandardCharsets.UTF_8;
    }

    private static HttpRoute route(HttpHost target, HttpContext context) {
        boolean secure = "https".equalsIgnoreCase(target.getSchemeName());
        int port = target.getPort() != -1 ? target.getPort() : secure ? 443 : 80;
        HttpHost withPort = new HttpHost(target.getSchemeName(), target.getHostName(), port);
        return context.getAttribute(PROXY) instanceof HttpHost proxy
                ? new HttpRoute(withPort, null, proxy, secure)
                : new HttpRoute(withPort, null, secure);
    }

    // ---- Connections ----

    private Pools pools() {
        OutboundNetwork.Settings settings = network.current();
        Pools current = pools;
        if (current != null && current.settings() == settings) {
            return current;
        }
        synchronized (this) {
            if (pools == null || pools.settings() != settings) {
                Pools previous = pools;
                pools = new Pools(settings, pool(settings, guard(settings)), pool(settings, SystemDefaultDnsResolver.INSTANCE));
                if (previous != null) {
                    retired.add(previous);
                }
            }
            return pools;
        }
    }

    private Pool pool(OutboundNetwork.Settings settings, DnsResolver resolver) {
        PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(resolver)
                // The JVM compares host name and certificate, as it did for the client of the JDK.
                .setTlsSocketStrategy(
                        new DefaultClientTlsStrategy(settings.sslContext(), HostnameVerificationPolicy.BUILTIN, null))
                .setMaxConnTotal(MAX_CONNECTIONS)
                .setMaxConnPerRoute(MAX_CONNECTIONS)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.of(connectTimeout))
                        .setSocketTimeout(Timeout.of(readTimeout))
                        .setTimeToLive(TimeValue.ofMinutes(5))
                        .build())
                .build();
        CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(connections)
                .setRoutePlanner(UpstreamHttpClient::route)
                .addExecInterceptorAfter(ChainElement.CONNECT.name(), PASSED, (request, scope, chain) -> {
                    scope.clientContext.setAttribute(PASSED, true);
                    return chain.proceed(request, scope);
                })
                .setRetryStrategy(new OnceIfTheConnectionWasStale())
                .disableRedirectHandling()
                .disableContentCompression()
                .disableCookieManagement()
                .disableDefaultUserAgent()
                .build();
        return new Pool(client, connections);
    }

    /**
     * One address, as before: an upstream that does not answer costs the client one connect
     * timeout, not one for each of its addresses.
     */
    private static DnsResolver guard(OutboundNetwork.Settings settings) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                try {
                    return new InetAddress[] {settings.addresses().resolve(host)[0]};
                } catch (AddressNotAllowedException e) {
                    // The interface knows no other exception. translate() takes it out again.
                    throw (UnknownHostException) new UnknownHostException(host).initCause(e);
                }
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
    }

    private void closeIdleConnections() {
        try {
            Pools current = pools;
            if (current != null) {
                current.guarded().connections().closeIdle(TimeValue.of(IDLE));
                current.trusting().connections().closeIdle(TimeValue.of(IDLE));
            }
            retired.removeIf(old -> closeIfUnused(old.guarded()) & closeIfUnused(old.trusting()));
        } catch (RuntimeException e) {
            log.debug("Could not close idle upstream connections", e);
        }
    }

    private static boolean closeIfUnused(Pool pool) {
        pool.connections().closeIdle(TimeValue.ZERO_MILLISECONDS);
        if (pool.connections().getTotalStats().getLeased() > 0) {
            return false;
        }
        try {
            pool.client().close();
        } catch (IOException e) {
            log.debug("Could not close upstream connections", e);
        }
        return true;
    }

    /**
     * A connection from the pool may have been closed by the server in the meantime, which shows
     * only when it is used. Nothing else is repeated here, least of all because of a status code.
     */
    private static final class OnceIfTheConnectionWasStale implements HttpRequestRetryStrategy {

        @Override
        public boolean retryRequest(HttpRequest request, IOException failure, int attempts, HttpContext context) {
            return attempts <= 1
                    && (failure instanceof NoHttpResponseException || failure.getClass() == SocketException.class)
                    && HttpClientContext.cast(context).getEndpointDetails() != null
                    && HttpClientContext.cast(context).getEndpointDetails().getRequestCount() > 1;
        }

        @Override
        public boolean retryRequest(HttpResponse response, int attempts, HttpContext context) {
            return false;
        }

        @Override
        public TimeValue getRetryInterval(
                HttpRequest request, IOException failure, int attempts, HttpContext context) {
            return TimeValue.ZERO_MILLISECONDS;
        }

        @Override
        public TimeValue getRetryInterval(HttpResponse response, int attempts, HttpContext context) {
            return TimeValue.ZERO_MILLISECONDS;
        }
    }

    // ---- The answer ----

    private static Map<String, List<String>> headersOf(ClassicHttpResponse response) {
        var headers = new HashMap<String, List<String>>();
        for (Header header : response.getHeaders()) {
            headers.computeIfAbsent(header.getName(), name -> new ArrayList<>()).add(header.getValue());
        }
        return headers;
    }

    /** Closing it closes the response. A connection whose body was not read to the end is not used again. */
    private static InputStream bodyOf(ClassicHttpResponse response) throws IOException {
        HttpEntity entity = response.getEntity();
        InputStream content = entity == null ? null : entity.getContent();
        if (content == null) {
            response.close();
            return null;
        }
        return new FilterInputStream(content) {
            @Override
            public void close() throws IOException {
                response.close();
            }
        };
    }

    /** Into the exceptions the callers tell apart, which are those of the JDK. */
    private static IOException translate(IOException failure, Via via, URI target) {
        if (failure instanceof UnknownHostException && failure.getCause() instanceof AddressNotAllowedException refusal) {
            log.warn("Refused to connect to {} for {}: {}",
                    refusal.address(), via == null ? target.getHost() : "the proxy " + via.host(), refusal.getMessage());
            return refusal;
        }
        if (failure instanceof ConnectTimeoutException) {
            return timedOut(new HttpConnectTimeoutException("HTTP connect timed out"), failure);
        }
        if (failure instanceof SocketTimeoutException) {
            return timedOut(new HttpTimeoutException("request timed out"), failure);
        }
        return failure;
    }

    private static IOException timedOut(HttpTimeoutException timeout, IOException cause) {
        timeout.initCause(cause);
        return timeout;
    }

    private static IOException proxyRefused(Via via, URI target, int status) {
        return new IOException(status == 407
                ? "The HTTP proxy does not accept its login (status 407)"
                : "The HTTP proxy %s:%d does not connect to %s (status %d)".formatted(
                        via.host(), via.port(), target.getHost(), status));
    }

    // ---- URLs ----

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

    private static URI resolve(URI current, String location) throws IOException {
        try {
            return current.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new IOException("Upstream redirects to an invalid URL", e);
        }
    }

    /** User name and password in a URL were never sent by earlier versions either. */
    private static URI withoutUserInfo(URI uri) throws IOException {
        if (uri.getRawUserInfo() == null) {
            return uri;
        }
        try {
            return new URI(uri.toString().replaceFirst("//[^/?#]*@", "//"));
        } catch (URISyntaxException e) {
            throw new IOException("Invalid URL", e);
        }
    }

    private static ScheduledThreadPoolExecutor timer() {
        var executor = new ScheduledThreadPoolExecutor(2, task -> {
            var thread = new Thread(task, "upstream-http-timer");
            thread.setDaemon(true);
            return thread;
        });
        // One task per request, nearly all of them cancelled within milliseconds.
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
