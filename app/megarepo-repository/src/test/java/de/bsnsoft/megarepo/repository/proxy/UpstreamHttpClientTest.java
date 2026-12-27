package de.bsnsoft.megarepo.repository.proxy;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import de.bsnsoft.megarepo.core.network.AddressNotAllowedException;
import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Where connections go, whom they trust and when a change of the settings applies. */
@Timeout(60)
class UpstreamHttpClientTest {

    private static final String STORE_PASSWORD = "changeit";
    /** Reserved for documentation (RFC 5737): public as far as anybody can tell, and nobody there. */
    private static final String PUBLIC_ADDRESS = "192.0.2.1";

    @TempDir
    private static Path directory;

    private static KeyStore ownCertificate;

    private final List<AutoCloseable> servers = new ArrayList<>();
    private final OutboundNetwork network = new OutboundNetwork();
    private final UpstreamHttpClient client =
            new UpstreamHttpClient(network, Duration.ofMillis(500), Duration.ofSeconds(5));

    @BeforeAll
    static void createCertificate() throws Exception {
        Path file = directory.resolve("own.p12");
        Process keytool = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                        "-genkeypair", "-alias", "own", "-keyalg", "EC", "-dname", "CN=localhost",
                        "-ext", "san=dns:localhost", "-validity", "2", "-storetype", "PKCS12",
                        "-keystore", file.toString(), "-storepass", STORE_PASSWORD)
                .redirectErrorStream(true)
                .redirectOutput(directory.resolve("keytool.log").toFile())
                .start();
        assertThat(keytool.waitFor()).isZero();
        ownCertificate = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            ownCertificate.load(in, STORE_PASSWORD.toCharArray());
        }
    }

    @AfterEach
    void stopServers() throws Exception {
        for (AutoCloseable server : servers) {
            server.close();
        }
    }

    // ── Addresses ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("a name that points here after it was judged does not lead here")
    void rebinding() throws Exception {
        var requests = new AtomicInteger();
        int port = http(requests, "secret of this machine");
        var lookups = new AtomicInteger();
        network.useAddresses(AddressPolicy.publicOnly().resolvingWith(host -> new InetAddress[] {
            InetAddress.getByName(lookups.getAndIncrement() == 0 ? PUBLIC_ADDRESS : "127.0.0.1")
        }), Set.of());

        assertThatThrownBy(() -> get("http://rebinding.example:" + port + "/")).isInstanceOf(IOException.class);

        // One lookup: what was judged is what was connected to. A second one would have led here.
        assertThat(lookups).hasValue(1);
        assertThat(requests).hasValue(0);

        assertThatThrownBy(() -> get("http://rebinding.example:" + port + "/"))
                .isInstanceOf(AddressNotAllowedException.class);
        assertThat(requests).hasValue(0);
    }

    @Test
    @DisplayName("of several addresses only the allowed ones are used")
    void mixedAnswer() {
        network.useAddresses(AddressPolicy.publicOnly().resolvingWith(host -> new InetAddress[] {
            InetAddress.getByName("169.254.169.254"), InetAddress.getByName(PUBLIC_ADDRESS)
        }), Set.of());

        // Nobody is at the public address, so this times out. The other one would have been refused.
        assertThatThrownBy(() -> get("http://mixed.example/"))
                .isInstanceOfAny(HttpConnectTimeoutException.class, java.net.ConnectException.class,
                        java.net.NoRouteToHostException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://169.254.169.254/latest/meta-data/", "http://metadata.google.internal/computeMetadata/v1/",
        "http://localhost/", "http://127.0.0.1/", "http://2130706433/", "http://10.1.2.3/", "http://[::1]/"
    })
    @DisplayName("behind a proxy, a redirect to a forbidden place is not passed on to the proxy")
    void redirectBehindProxy(String forbidden) throws Exception {
        var proxy = new Proxy(request -> "HTTP/1.1 302 Found\r\nLocation: " + forbidden + "\r\nContent-Length: 0\r\n\r\n");
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.port(), null, null, List.of()));

        assertThatThrownBy(() -> get("http://registry.example/")).isInstanceOf(AddressNotAllowedException.class);

        assertThat(proxy.requests).containsExactly("GET http://registry.example/ HTTP/1.1");
    }

    @Test
    @DisplayName("a redirect that leaves the proxy is judged by the address of its target")
    void redirectToDirectConnection() throws Exception {
        var proxy = new Proxy(request ->
                "HTTP/1.1 302 Found\r\nLocation: http://intern.corp.example/\r\nContent-Length: 0\r\n\r\n");
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.port(), null, null, List.of("*.corp.example")));
        network.useAddresses(AddressPolicy.publicOnly()
                .resolvingWith(host -> new InetAddress[] {InetAddress.getByName("10.1.2.3")}), Set.of());

        assertThatThrownBy(() -> get("http://registry.example/"))
                .isInstanceOfSatisfying(AddressNotAllowedException.class, refusal -> {
                    assertThat(refusal.canBeAllowed()).isTrue();
                    assertThat(refusal.address()).isEqualTo("10.1.2.3");
                    // It ends up in a response, and the address is nobody's business.
                    assertThat(refusal.getMessage()).contains("intern.corp.example").doesNotContain("10.1.2.3");
                });
    }

    @Test
    @DisplayName("the proxy of a single repository has to be at an allowed address, or approved")
    void proxyOfARepository() throws Exception {
        var proxy = new Proxy(request -> "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok");
        var own = new RemoteHttpClient.HttpProxyConfig("127.0.0.1", proxy.port());
        var request = new UpstreamRequest(
                "GET", URI.create("http://registry.example/"), Map.of(), Duration.ofSeconds(5), own);

        assertThatThrownBy(() -> client.send(request)).isInstanceOf(AddressNotAllowedException.class);
        assertThat(proxy.requests).isEmpty();

        network.useAddresses(AddressPolicy.publicOnly(), Set.of("127.0.0.1:" + proxy.port()));
        assertThat(client.send(request).text()).isEqualTo("ok");
    }

    // ── Certificates ────────────────────────────────────────────────────────

    @Test
    @DisplayName("an added certificate is accepted at once, and no longer once it is removed")
    void certificates() throws Exception {
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        String url = "https://localhost:" + https() + "/";

        assertThatThrownBy(() -> get(url)).isInstanceOf(SSLException.class);

        network.trust(List.of((X509Certificate) ownCertificate.getCertificate("own")));
        assertThat(get(url)).isEqualTo("over tls");
        assertThat(get(url)).isEqualTo("over tls");

        network.trust(List.of());
        assertThatThrownBy(() -> get(url)).isInstanceOf(SSLException.class);
    }

    @Test
    @DisplayName("an added certificate does not stand for other host names")
    void hostNameStillCounts() throws Exception {
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        network.trust(List.of((X509Certificate) ownCertificate.getCertificate("own")));

        assertThatThrownBy(() -> get("https://127.0.0.1:" + https() + "/")).isInstanceOf(SSLException.class);
    }

    // ── Proxies ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a proxy set at runtime gets its login for https as well, without being asked")
    void loginForTunnels() throws Exception {
        var proxy = new Proxy(request -> "HTTP/1.1 407 Login\r\nProxy-Authenticate: Basic realm=\"company\"\r\n"
                + "Content-Length: 0\r\nConnection: close\r\n\r\n");
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.port(), "corp", "pässword", List.of()));

        assertThatThrownBy(() -> get("https://upstream.example/"))
                .hasMessage("The HTTP proxy does not accept its login (status 407)");

        assertThat(proxy.requests.getFirst()).isEqualTo("CONNECT upstream.example:443 HTTP/1.1");
        assertThat(proxy.headers.getFirst()).contains("Proxy-Authorization: Basic "
                + java.util.Base64.getEncoder().encodeToString("corp:pässword".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    @DisplayName("a proxy that refuses a target is named in the error")
    void refusedTunnel() throws Exception {
        var proxy = new Proxy(request -> "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.port(), null, null, List.of()));

        assertThatThrownBy(() -> get("https://upstream.example/"))
                .hasMessage("The HTTP proxy 127.0.0.1:%d does not connect to upstream.example (status 403)"
                        .formatted(proxy.port()));
    }

    // ── Time ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("an answer that only trickles in is given up in time")
    void deadline() throws Exception {
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        var server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        servers.add(server);
        Thread.ofVirtual().start(() -> {
            try (Socket connection = server.accept()) {
                connection.getOutputStream().write("HTTP/1.1 200 OK\r\n".getBytes(StandardCharsets.US_ASCII));
                for (int i = 0; i < 100; i++) {
                    connection.getOutputStream().write(("X-Later-" + i + ": 1\r\n").getBytes(StandardCharsets.US_ASCII));
                    Thread.sleep(100);
                }
            } catch (IOException | InterruptedException e) {
                // The client has gone, as it should.
            }
        });

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.send(UpstreamRequest.get(
                        URI.create("http://127.0.0.1:" + server.getLocalPort() + "/"), Map.of(), Duration.ofMillis(700))))
                .isInstanceOf(HttpTimeoutException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    @DisplayName("a connection the server has closed in the meantime does not fail the next request")
    void staleConnection() throws Exception {
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        var connections = new AtomicInteger();
        var server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        servers.add(server);
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try (Socket connection = server.accept()) {
                    connections.incrementAndGet();
                    readHead(connection);
                    // Promises to keep the connection, and closes it when the next request arrives.
                    connection.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
                    if (connections.get() == 1) {
                        readHead(connection);
                    }
                } catch (IOException e) {
                    return;
                }
            }
        });
        String url = "http://127.0.0.1:" + server.getLocalPort() + "/";

        assertThat(get(url)).isEqualTo("ok");
        assertThat(get(url)).isEqualTo("ok");
        assertThat(connections).hasValue(2);
    }

    @Test
    @DisplayName("a download that is running when the settings change ends normally")
    void changeDuringDownload() throws Exception {
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        var requests = new AtomicInteger();
        String content = "x".repeat(3_000_000);
        String url = "http://127.0.0.1:" + http(requests, content) + "/";

        try (UpstreamResponse running = client.send(request(url))) {
            assertThat(running.body().readNBytes(10)).hasSize(10);
            network.trust(List.of((X509Certificate) ownCertificate.getCertificate("own")));
            assertThat(get(url)).hasSize(content.length());
            assertThat(running.body().readAllBytes()).hasSize(content.length() - 10);
        }
    }

    // ── Servers ─────────────────────────────────────────────────────────────

    private String get(String url) throws IOException {
        return client.send(request(url)).text();
    }

    private static UpstreamRequest request(String url) {
        return UpstreamRequest.get(URI.create(url), Map.of(), Duration.ofSeconds(5));
    }

    private int http(AtomicInteger requests, String body) throws IOException {
        return start(HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0), requests, body);
    }

    private int https() throws Exception {
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(ownCertificate, STORE_PASSWORD.toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        var server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        return start(server, new AtomicInteger(), "over tls");
    }

    private int start(HttpServer server, AtomicInteger requests, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.setExecutor(task -> Thread.ofVirtual().start(task));
        server.start();
        servers.add(() -> server.stop(0));
        return server.getAddress().getPort();
    }

    private static List<String> readHead(Socket connection) throws IOException {
        var in = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.ISO_8859_1));
        var lines = new ArrayList<String>();
        String line;
        while ((line = in.readLine()) != null && !line.isEmpty()) {
            lines.add(line);
        }
        return lines;
    }

    /** Answers every request itself. */
    private final class Proxy {

        private final ServerSocket socket = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private final List<List<String>> headers = new CopyOnWriteArrayList<>();

        Proxy(Function<String, String> answers) throws IOException {
            servers.add(socket);
            Thread.ofVirtual().start(() -> {
                while (!socket.isClosed()) {
                    try (Socket connection = socket.accept()) {
                        List<String> head = readHead(connection);
                        if (!head.isEmpty()) {
                            requests.add(head.getFirst());
                            headers.add(head.subList(1, head.size()));
                            connection.getOutputStream()
                                    .write(answers.apply(head.getFirst()).getBytes(StandardCharsets.US_ASCII));
                        }
                    } catch (IOException e) {
                        // Over, or the client has gone.
                    }
                }
            });
        }

        int port() {
            return socket.getLocalPort();
        }
    }
}
