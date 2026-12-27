package de.bsnsoft.megarepo.format.docker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pulls through a proxy repository in a company network: the only way out is a forward proxy
 * that wants a login, and names on the internet cannot be resolved. The forward proxy of this
 * test answers for all the hosts itself, and notes who has sent which credentials where.
 */
class DockerProxyTest extends DockerRegistryTest {

    private static final String PROXY_LOGIN = basic("corp", "proxy password");
    private static final String REGISTRY_LOGIN = basic("hub", "registry password");

    private static final byte[] CONFIG = bytes("config");
    private static final byte[] LAYER = "layer ".repeat(20_000).getBytes(StandardCharsets.UTF_8);
    private static final byte[] IMAGE = json(image(CONFIG, LAYER));
    private static final byte[] NEWER_IMAGE = json(image(CONFIG));

    /** One request as the forward proxy sees it. */
    private record Seen(String method, String host, String path, String authorization) {}

    @FunctionalInterface
    private interface Answer {
        void to(HttpExchange exchange) throws IOException;
    }

    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    /** By host and path; what is not in here is a 404. */
    private final Map<String, Answer> upstream = new HashMap<>();
    private String realm = "http://registry.example/token";
    private HttpServer forwardProxy;
    private RemoteHttpClient remoteHttpClient;
    private RepositoryConfig proxy;

    @BeforeEach
    void startUpstream() {
        serve("registry.example/v2/app/manifests/latest", manifest(IMAGE));
        serve("registry.example/v2/app/manifests/" + digest(IMAGE), manifest(IMAGE));
        serve("registry.example/v2/app/blobs/" + digest(CONFIG), blob(CONFIG));
        serve("registry.example/v2/app/blobs/" + digest(LAYER), redirect("http://cdn.example/layer?signature=1"));
        serve("cdn.example/layer", blob(LAYER));
        proxy = proxyRepository("proxied", Map.of("username", "hub", "password", "registry password"));
    }

    @AfterEach
    void stopUpstream() {
        forwardProxy.stop(0);
    }

    @Override
    DockerProxyClient proxyClient() {
        try {
            forwardProxy = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        forwardProxy.setExecutor(Executors.newCachedThreadPool(task -> {
            var thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        forwardProxy.createContext("/", this::handle);
        forwardProxy.start();
        var network = new OutboundNetwork();
        network.useAddresses(
                AddressPolicy.publicOnly(), Set.of("127.0.0.1:" + forwardProxy.getAddress().getPort()));
        remoteHttpClient = new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(2), "MegaRepo", 0, outbound("corp", "proxy password"),
                network);
        // Without a pause: what an upstream does next is up to the test.
        var availability = new UpstreamAvailability(Duration.ZERO, new SimpleMeterRegistry());
        return new DockerProxyClient(remoteHttpClient, availability, Duration.ofSeconds(2), "MegaRepo", new DockerProperties(
                new DockerProperties.Gc(GRACE_PERIOD),
                new DockerProperties.Proxy(List.of("trusting.example=tokens.example"))));
    }

    private OutboundProxyProperties outbound(String username, String password) {
        return new OutboundProxyProperties(
                true, "127.0.0.1", forwardProxy.getAddress().getPort(), username, password, List.of());
    }

    // ---- Who gets which credentials ----

    @Test
    @DisplayName("credentials go to the registry's token server, tokens to the registry, nothing to the CDN")
    void credentials() {
        assertThat(pullThrough(proxy, "app", "latest")).isEqualTo("complete");

        assertThat(seen).containsExactly(
                new Seen("GET", "registry.example", "/v2/app/manifests/latest", null),
                new Seen("GET", "registry.example", "/token", REGISTRY_LOGIN),
                new Seen("GET", "registry.example", "/v2/app/manifests/latest", "Bearer hub"),
                new Seen("GET", "registry.example", "/v2/app/blobs/" + digest(CONFIG), "Bearer hub"),
                new Seen("GET", "registry.example", "/v2/app/blobs/" + digest(LAYER), "Bearer hub"),
                new Seen("GET", "cdn.example", "/layer", null));
        seen.clear();
        assertThat(pullThrough(proxy, "app", "latest")).as("from the cache").isEqualTo("complete");
        assertThat(seen).isEmpty();
        assertThat(componentRepository.findByRepositoryIdAndNamespaceAndNameAndVersion(proxy.id(), "", "app", "latest"))
                .as("found by the search").isPresent();
    }

    @Test
    @DisplayName("a token server on another host gets no credentials, unless the operator allows it")
    void foreignTokenServer() {
        realm = "https://tokens.example/token";
        // Behind https, this proxy only sees that a connection to the token server is wanted.
        assertThat(status(get(proxy, "v2/app/manifests/latest"))).isEqualTo(502);

        realm = "http://tokens.example/token";
        assertThat(status(get(proxy, "v2/app/manifests/latest"))).isEqualTo(200);
        assertThat(seen).contains(new Seen("GET", "tokens.example", "/token", null));

        // Allowed, but the password would be readable on the way.
        seen.clear();
        var trusting = proxyRepository("trusting", "http://trusting.example",
                Map.of("username", "hub", "password", "registry password"));
        serve("trusting.example/v2/app/manifests/latest", manifest(IMAGE));
        assertThat(status(get(trusting, "v2/app/manifests/latest"))).isEqualTo(200);
        assertThat(seen).contains(new Seen("GET", "tokens.example", "/token", null));
        assertThat(seen).extracting(Seen::authorization).doesNotContain(REGISTRY_LOGIN);
    }

    @Test
    @DisplayName("a registry with Basic login gets the credentials, but not whoever it redirects to")
    void basicLogin() {
        realm = null;

        assertThat(pullThrough(proxy, "app", "latest")).isEqualTo("complete");

        assertThat(seen).contains(new Seen("GET", "cdn.example", "/layer", null));
        assertThat(seen).filteredOn(request -> request.host().equals("registry.example"))
                .extracting(Seen::authorization)
                .containsOnly(null, REGISTRY_LOGIN);
    }

    @Test
    @DisplayName("a token server that redirects does not pass the credentials on")
    void redirectingTokenServer() {
        serve("registry.example/token", redirect("http://elsewhere.example/token"));

        get(proxy, "v2/app/manifests/latest");

        assertThat(seen).contains(
                new Seen("GET", "registry.example", "/token", REGISTRY_LOGIN),
                new Seen("GET", "elsewhere.example", "/token", null));
    }

    @Test
    @DisplayName("a repository without credentials does not use the token of one that has them")
    void tokensAreNotShared() {
        var anonymous = proxyRepository("anonymous", Map.of());
        get(proxy, "v2/app/manifests/latest");
        get(anonymous, "v2/app/manifests/latest");

        assertThat(seen).extracting(Seen::authorization)
                .containsExactly(null, REGISTRY_LOGIN, "Bearer hub", null, null, "Bearer anonymous");
    }

    @Test
    @DisplayName("refused credentials are named as the reason")
    void wrongCredentials() {
        serve("registry.example/token", status(401));

        FormatResponse answer = get(proxy, "v2/app/manifests/latest");

        assertThat(status(answer)).isEqualTo(502);
        assertThat(((ErrorResponseWithHeaders) answer).message())
                .contains("registry.example does not accept the credentials")
                .doesNotContain("registry password");
    }

    // ---- The way out ----

    @Test
    @DisplayName("a proxy that is changed at runtime is used from the next request on")
    void proxyChangedAtRuntime() {
        remoteHttpClient.applyRuntimeConfig(outbound("corp", "wrong"));
        FormatResponse refused = get(proxy, "v2/app/manifests/latest");
        assertThat(((ErrorResponseWithHeaders) refused).message()).contains("status 407");

        remoteHttpClient.applyRuntimeConfig(outbound("corp", "proxy password"));
        assertThat(status(get(proxy, "v2/app/manifests/latest"))).isEqualTo(200);
    }

    @Test
    @DisplayName("the HTTP proxy of a single repository goes before that of the instance")
    void proxyOfTheRepository() {
        remoteHttpClient.applyRuntimeConfig(OutboundProxyProperties.disabled());
        var own = proxyRepository("own", Map.of("httpProxy", Map.of(
                "host", "127.0.0.1", "port", forwardProxy.getAddress().getPort(),
                "username", "corp", "password", "proxy password")));

        assertThat(status(get(own, "v2/app/manifests/latest"))).isEqualTo(200);
        assertThat(status(get(proxy, "v2/app/manifests/latest"))).as("without a proxy").isEqualTo(502);
    }

    @Test
    @DisplayName("a redirect to an internal address is not followed")
    void redirectToAnInternalAddress() {
        for (String target : List.of("http://127.0.0.1:1/x", "http://169.254.169.254/latest", "file:///etc/passwd")) {
            seen.clear();
            serve("registry.example/v2/app/blobs/" + digest(LAYER), redirect(target));
            assertThat(status(get(proxy, "v2/app/blobs/" + digest(LAYER)))).as(target).isEqualTo(502);
            assertThat(seen).extracting(Seen::host).containsOnly("registry.example");
        }
    }

    // ---- What gets into the cache ----

    @Test
    @DisplayName("content that breaks off, stalls or has another digest is not stored")
    void damagedTransfers() {
        Map<String, Answer> damages = Map.of(
                "too short", exchange -> {
                    exchange.sendResponseHeaders(200, LAYER.length);
                    exchange.getResponseBody().write(LAYER, 0, 50_000);
                    exchange.getResponseBody().flush();
                    exchange.close();
                },
                "short without a length", exchange -> {
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write(LAYER, 0, 50_000);
                    exchange.close();
                },
                "stalled", exchange -> {
                    exchange.sendResponseHeaders(200, LAYER.length);
                    exchange.getResponseBody().write(LAYER, 0, 50_000);
                    exchange.getResponseBody().flush();
                    sleep(60_000);
                    exchange.close();
                },
                "other content", blob(bytes("something else")));

        damages.forEach((name, damage) -> {
            serve("cdn.example/layer", damage);
            Instant start = Instant.now();
            assertThat(status(get(proxy, "v2/app/blobs/" + digest(LAYER)))).as(name).isEqualTo(502);
            assertThat(Duration.between(start, Instant.now())).as(name).isLessThan(Duration.ofSeconds(20));
            assertThat(paths()).as(name).isEmpty();
        });
        serve("cdn.example/layer", blob(LAYER));
        assertThat(content(get(proxy, "v2/app/blobs/" + digest(LAYER)))).isEqualTo(LAYER);
        assertConsistent();
    }

    @Test
    @DisplayName("a manifest with another digest, or a login page in its place, is not stored")
    void damagedManifests() {
        serve("registry.example/v2/app/manifests/" + digest(IMAGE), manifest(NEWER_IMAGE));
        assertThat(status(get(proxy, "v2/app/manifests/" + digest(IMAGE)))).isEqualTo(502);

        serve("registry.example/v2/app/manifests/latest", exchange -> {
            exchange.getResponseHeaders().set("Docker-Content-Digest", digest(NEWER_IMAGE));
            send(exchange, 200, IMAGE);
        });
        assertThat(status(get(proxy, "v2/app/manifests/latest"))).isEqualTo(502);

        serve("registry.example/v2/app/manifests/latest", blob(bytes("<html>Please log in</html>")));
        assertThat(status(get(proxy, "v2/app/manifests/latest"))).isEqualTo(502);
        assertThat(paths()).isEmpty();
    }

    @Test
    @DisplayName("clients that want the same layer at the same time cause one download")
    void simultaneousPulls() {
        get(proxy, "v2/app/manifests/latest");
        serve("cdn.example/layer", exchange -> {
            sleep(300);
            send(exchange, 200, LAYER);
        });

        var pulls = IntStream.range(0, 10)
                .mapToObj(i -> CompletableFuture.supplyAsync(
                        () -> content(get(proxy, "v2/app/blobs/" + digest(LAYER))), Executors.newCachedThreadPool()))
                .toList();

        assertThat(pulls).allSatisfy(pull -> assertThat(pull.join()).isEqualTo(LAYER));
        assertThat(seen).filteredOn(request -> request.host().equals("cdn.example")).hasSize(1);
        assertConsistent();
    }

    @Test
    @DisplayName("cached content that has disappeared is fetched again")
    void lostContent() {
        pullThrough(proxy, "app", "latest");
        for (var asset : assetRepository.findAll()) {
            blobStores.get("default").delete(BlobRef.parse(asset.getBlobRef()));
        }

        assertThat(pullThrough(proxy, "app", "latest")).isEqualTo("complete");
        assertConsistent();
    }

    // ---- Tags ----

    @Test
    @DisplayName("an expired tag costs a HEAD, which Docker Hub does not count, and a GET only if it has moved")
    void expiredTag() {
        get(proxy, "v2/app/manifests/latest");
        expire();
        seen.clear();

        assertThat(status(get(proxy, "v2/app/manifests/latest"))).isEqualTo(200);
        assertThat(seen).extracting(Seen::method).containsExactly("HEAD");
        seen.clear();
        get(proxy, "v2/app/manifests/latest");
        assertThat(seen).as("fresh again").isEmpty();

        serve("registry.example/v2/app/manifests/latest", manifest(NEWER_IMAGE));
        expire();
        assertThat(content(get(proxy, "v2/app/manifests/latest"))).isEqualTo(NEWER_IMAGE);
        assertThat(seen).extracting(Seen::method).containsExactly("HEAD", "GET");

        // Back to an image that is in the cache already.
        serve("registry.example/v2/app/manifests/latest", manifest(IMAGE));
        expire();
        seen.clear();
        assertThat(content(get(proxy, "v2/app/manifests/latest"))).isEqualTo(IMAGE);
        assertThat(seen).extracting(Seen::method).containsExactly("HEAD");
    }

    @Test
    @DisplayName("if the upstream cannot answer, the cached tag is served; without one its answer is passed on")
    void upstreamWithoutAnswer() {
        get(proxy, "v2/app/manifests/latest");
        Answer rateLimit = exchange -> {
            exchange.getResponseHeaders().set("Retry-After", "120");
            send(exchange, 429, bytes("{}"));
        };
        for (Answer failure : List.of(rateLimit, status(503), status(401))) {
            serve("registry.example/v2/app/manifests/latest", failure);
            serve("registry.example/v2/app/manifests/new", failure);
            expire();
            assertThat(content(get(proxy, "v2/app/manifests/latest"))).isEqualTo(IMAGE);
        }
        assertThat(status(get(proxy, "v2/app/manifests/new"))).isEqualTo(404);
        serve("registry.example/v2/app/manifests/new", status(503));
        assertThat(status(get(proxy, "v2/app/manifests/new"))).isEqualTo(502);
        serve("registry.example/v2/app/manifests/new", rateLimit);
        FormatResponse limited = get(proxy, "v2/app/manifests/new");
        assertThat(status(limited)).isEqualTo(429);
        assertThat(errorCode(limited)).isEqualTo("TOOMANYREQUESTS");
        assertThat(((ErrorResponseWithHeaders) limited).headers()).containsEntry("Retry-After", "120");
    }

    @Test
    @DisplayName("a tag list that comes in pages links to its next page here, not at the upstream")
    void tagPages() {
        serve("registry.example/v2/app/tags/list", exchange -> {
            exchange.getResponseHeaders().set("Link", "</v2/app/tags/list?last=b&n=2>; rel=\"next\"");
            send(exchange, 200, bytes("{\"name\":\"app\",\"tags\":[\"a\",\"b\"]}"));
        });

        var tags = (ContentResponse) get(proxy, "v2/app/tags/list");

        assertThat(tags.headers())
                .containsEntry("Link", "</repository/proxied/v2/app/tags/list?last=b&n=2>; rel=\"next\"");
    }

    @Test
    @DisplayName("without the upstream, the tag list falls back to the cache, but never to an empty list")
    void tagsWithoutUpstream() {
        get(proxy, "v2/app/manifests/latest");
        serve("registry.example/v2/app/tags/list", status(503));
        serve("registry.example/v2/other/tags/list", status(503));

        assertThat(new String(content(get(proxy, "v2/app/tags/list")))).contains("[\"latest\"]");
        assertThat(status(get(proxy, "v2/other/tags/list"))).isEqualTo(502);
    }

    @Test
    @DisplayName("HEAD for a layer that is not cached asks the upstream and downloads nothing")
    void headBlob() {
        var response = (ContentResponse) send(proxy, "HEAD", "v2/app/blobs/" + digest(LAYER));

        assertThat(response.contentLength()).isEqualTo(LAYER.length);
        assertThat(seen).extracting(Seen::method).containsExactly("HEAD", "GET", "HEAD", "HEAD");
        assertThat(paths()).isEmpty();
    }

    @Test
    @DisplayName("official images of Docker Hub are found under their short name")
    void shortNames() {
        assertThat(upstreamOf("https://registry-1.docker.io/").imageName("nginx")).isEqualTo("library/nginx");
        assertThat(upstreamOf("https://registry-1.docker.io/").imageName("team/app")).isEqualTo("team/app");
        assertThat(upstreamOf("https://ghcr.io").imageName("nginx")).isEqualTo("nginx");
    }

    private DockerUpstream upstreamOf(String url) {
        return DockerUpstream.of(new RepositoryConfig(
                null, "x", "docker", RepositoryType.PROXY, true, "default", Map.of("proxy", Map.of("remoteUrl", url))));
    }

    // ---- The client ----

    private RepositoryConfig proxyRepository(String name, Map<String, Object> attributes) {
        return proxyRepository(name, "http://registry.example/", attributes);
    }

    private RepositoryConfig proxyRepository(String name, String url, Map<String, Object> attributes) {
        Map<String, Object> all = new HashMap<>(attributes);
        all.put("remoteUrl", url);
        return repository(name, RepositoryType.PROXY, Map.of("proxy", all));
    }

    private FormatResponse send(RepositoryConfig repository, String method, String path) {
        var request = new MockHttpServletRequest(method, "/repository/" + repository.name() + "/" + path);
        return registry.handleProxyGet(repository, path, request);
    }

    private FormatResponse get(RepositoryConfig repository, String path) {
        return send(repository, "GET", path);
    }

    private String pullThrough(RepositoryConfig repository, String image, String tag) {
        FormatResponse manifest = get(repository, "v2/" + image + "/manifests/" + tag);
        if (status(manifest) != 200) {
            return "manifest: " + status(manifest);
        }
        assertThat(content(manifest)).isEqualTo(IMAGE);
        for (byte[] blob : List.of(CONFIG, LAYER)) {
            FormatResponse answer = get(repository, "v2/" + image + "/blobs/" + digest(blob));
            if (status(answer) != 200) {
                return "blob: " + status(answer);
            }
            assertThat(content(answer)).isEqualTo(blob);
        }
        return "complete";
    }

    private void expire() {
        jdbc.update("UPDATE assets SET last_modified = now() - INTERVAL '1 hour'");
    }

    // ---- The upstream ----

    private void serve(String hostAndPath, Answer answer) {
        upstream.put(hostAndPath, answer);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!PROXY_LOGIN.equals(exchange.getRequestHeaders().getFirst("Proxy-Authorization"))) {
                exchange.getResponseHeaders().set("Proxy-Authenticate", "Basic realm=\"company\"");
                exchange.sendResponseHeaders(407, -1);
                return;
            }
            URI uri = exchange.getRequestURI();
            if (uri.getHost() == null) {
                // CONNECT: no https in this test.
                exchange.sendResponseHeaders(502, -1);
                return;
            }
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            seen.add(new Seen(exchange.getRequestMethod(), uri.getHost(), uri.getPath(), authorization));
            Answer answer = upstream.get(uri.getHost() + uri.getPath());
            if (answer != null && uri.getPath().equals("/token")) {
                answer.to(exchange);
            } else if (uri.getPath().equals("/token")) {
                String user = REGISTRY_LOGIN.equals(authorization) ? "hub" : "anonymous";
                send(exchange, 200, bytes("{\"token\":\"" + user + "\",\"expires_in\":300}"));
            } else if (uri.getPath().startsWith("/v2/") && !isLoggedIn(authorization)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", realm == null
                        ? "Basic realm=\"registry\""
                        : "Bearer realm=\"" + realm + "\",service=\"registry\",scope=\"repository:app:pull\"");
                send(exchange, 401, bytes("{}"));
            } else if (answer != null) {
                answer.to(exchange);
            } else {
                send(exchange, 404, bytes("{}"));
            }
        }
    }

    private boolean isLoggedIn(String authorization) {
        return realm == null
                ? REGISTRY_LOGIN.equals(authorization)
                : authorization != null && authorization.startsWith("Bearer ");
    }

    private static Answer manifest(byte[] manifest) {
        return exchange -> {
            exchange.getResponseHeaders().set("Content-Type", MANIFEST);
            exchange.getResponseHeaders().set("Docker-Content-Digest", digest(manifest));
            send(exchange, 200, manifest);
        };
    }

    private static Answer blob(byte[] content) {
        return exchange -> send(exchange, 200, content);
    }

    private static Answer status(int status) {
        return exchange -> send(exchange, status, bytes("{}"));
    }

    private static Answer redirect(String target) {
        return exchange -> {
            exchange.getResponseHeaders().set("Location", target);
            exchange.sendResponseHeaders(307, -1);
        };
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.getResponseHeaders().set("Content-Length", String.valueOf(body.length));
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder().encodeToString(bytes(username + ":" + password));
    }
}
