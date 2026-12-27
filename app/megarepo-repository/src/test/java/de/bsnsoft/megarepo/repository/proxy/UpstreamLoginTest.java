package de.bsnsoft.megarepo.repository.proxy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A company network: a forward proxy that wants a login, and behind it an upstream that
 * wants another one and sends clients on to a CDN that wants none. Each has to get its own
 * password, and only that.
 *
 * <p>The names exist in the proxy only, so nothing here can succeed by going around it.
 */
@Timeout(120)
class UpstreamLoginTest {

    private static final String PROXY_LOGIN = basic("corp", "proxy-password");
    private static final String UPSTREAM_LOGIN = basic("alice", "upstream-password");
    private static final String STORE_PASSWORD = "changeit";

    @TempDir
    private static Path directory;

    private final List<AutoCloseable> servers = new ArrayList<>();

    /** A certificate of our own, trusted the way an operator does it: a trust store for the JVM. */
    @BeforeAll
    static void createCertificate() throws Exception {
        Process keytool = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                        "-genkeypair", "-alias", "test", "-keyalg", "EC", "-dname", "CN=upstream.invalid",
                        "-ext", "san=dns:upstream.invalid,dns:cdn.invalid", "-validity", "2",
                        "-storetype", "PKCS12", "-keystore", directory.resolve("test.p12").toString(),
                        "-storepass", STORE_PASSWORD)
                .redirectErrorStream(true)
                .redirectOutput(directory.resolve("keytool.log").toFile())
                .start();
        assertEquals(0, keytool.waitFor(), () -> read(directory.resolve("keytool.log")));
    }

    @AfterEach
    void stopServers() throws Exception {
        for (AutoCloseable server : servers) {
            server.close();
        }
    }

    @ParameterizedTest(name = "{0} upstream, proxy set {1}")
    @CsvSource({"http,globally", "https,globally", "http,at the repository", "https,at the repository"})
    @DisplayName("the login at the upstream and the login at the proxy work together")
    void bothLoginsWork(String scheme, String proxySetting) throws Exception {
        var cdn = server(scheme, exchange -> answer(exchange, 200, "from the cdn"));
        var upstream = server(scheme, exchange -> {
            if (!UPSTREAM_LOGIN.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                answer(exchange, 401, "who are you?");
            } else if ("/moved.jar".equals(exchange.getRequestURI().getPath())) {
                redirect(exchange, scheme + "://cdn.invalid/files/moved.jar?signature=1");
            } else if ("/old/lib.jar".equals(exchange.getRequestURI().getPath())) {
                redirect(exchange, "/lib.jar");
            } else {
                answer(exchange, 200, "from the upstream");
            }
        });
        var proxy = new ForwardProxy(Map.of("upstream.invalid", upstream.port(), "cdn.invalid", cdn.port()));
        servers.add(proxy);

        List<String> answers = runClient(proxySetting, proxy.port(),
                scheme + "://upstream.invalid/lib.jar",
                scheme + "://upstream.invalid/old/lib.jar",
                scheme + "://upstream.invalid/moved.jar",
                scheme + "://cdn.invalid/linked-in-the-metadata.jar");

        assertEquals(
                List.of("200 from the upstream", "200 from the upstream", "200 from the cdn", "200 from the cdn"),
                answers);
        assertEquals(4, upstream.requests.size());
        assertEquals(2, cdn.requests.size());
        cdn.requests.forEach(request -> assertFalse(request.containsKey("authorization"), request::toString));
        for (Map<String, String> request : concat(upstream.requests, cdn.requests)) {
            assertFalse(request.containsKey("proxy-authorization"), request::toString);
            assertFalse(request.containsValue(PROXY_LOGIN), request::toString);
        }
        assertEquals(0, proxy.refused.size());
        proxy.accepted.forEach(request -> assertEquals(PROXY_LOGIN, request.get("proxy-authorization")));
        if ("https".equals(scheme)) {
            // Plain http is readable for the proxy, that is how it works. A tunnel must not be.
            proxy.accepted.forEach(request -> assertFalse(request.containsKey("authorization"), request::toString));
        }
    }

    @Test
    @DisplayName("a server reached without the proxy does not learn the login of the proxy")
    void directConnectionGetsNoProxyLogin() throws Exception {
        var upstream = server("http", exchange -> answer(exchange, 200, "direct"));
        var client = new RemoteHttpClient(Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0,
                new OutboundProxyProperties(true, "proxy.invalid", 3128, "corp", "proxy-password", List.of("127.0.0.*")),
                LocalUpstreams.allowed());

        String url = "http://127.0.0.1:" + upstream.port() + "/lib.jar";
        var response = client.fetchWithAuth(url, "alice", "upstream-password", Map.of());

        assertEquals(200, response.statusCode());
        assertEquals(UPSTREAM_LOGIN, upstream.requests.getFirst().get("authorization"));
        assertFalse(upstream.requests.getFirst().containsKey("proxy-authorization"));
    }

    @Test
    @DisplayName("without any proxy, a redirect does not take the login to another server either")
    void redirectWithoutProxy() throws Exception {
        var cdn = server("http", exchange -> answer(exchange, 200, "from the cdn"));
        var upstream = server("http",
                exchange -> redirect(exchange, "http://127.0.0.1:" + cdn.port() + "/lib.jar?signature=1"));
        var client = new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0, OutboundProxyProperties.disabled(),
                LocalUpstreams.allowed());

        var response = client.fetchWithAuth(
                "http://127.0.0.1:" + upstream.port() + "/lib.jar", "alice", "upstream-password", Map.of());

        assertEquals("from the cdn", new String(response.body().readAllBytes()));
        assertEquals(UPSTREAM_LOGIN, upstream.requests.getFirst().get("authorization"));
        assertFalse(cdn.requests.getFirst().containsKey("authorization"));
    }

    @Test
    @DisplayName("a new proxy password of a repository applies at once")
    void changedProxyPassword() throws Exception {
        var upstream = server("http", exchange -> answer(exchange, 200, "ok"));
        var proxy = new ForwardProxy(Map.of("upstream.invalid", upstream.port()));
        servers.add(proxy);
        var client = new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0, OutboundProxyProperties.disabled(),
                LocalUpstreams.allowed());
        var wrong = new RemoteHttpClient.HttpProxyConfig("127.0.0.1", proxy.port(), "corp", "typo");
        var right = new RemoteHttpClient.HttpProxyConfig("127.0.0.1", proxy.port(), "corp", "proxy-password");

        var refusal = assertThrows(IOException.class,
                () -> client.fetchViaProxy("http://upstream.invalid/a", Map.of(), wrong));
        assertEquals("The HTTP proxy does not accept its login (status 407)", refusal.getMessage());
        assertEquals(200, client.fetchViaProxy("http://upstream.invalid/a", Map.of(), right).statusCode());
    }

    /** The advisory sources build their own requests, one of them with a GitHub token. */
    @Test
    @DisplayName("a caller of the shared client can log in at its server through the proxy")
    void sharedClient() throws Exception {
        var upstream = server("http", exchange -> answer(exchange, 200, "advisories"));
        var proxy = new ForwardProxy(Map.of("upstream.invalid", upstream.port()));
        servers.add(proxy);
        var client = new RemoteHttpClient(Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0,
                new OutboundProxyProperties(true, "127.0.0.1", proxy.port(), "corp", "proxy-password", List.of()),
                LocalUpstreams.allowed());

        var response = client.upstreamHttpClient().send(UpstreamRequest.get(
                URI.create("http://upstream.invalid/advisories"),
                Map.of("Authorization", "Bearer token"), Duration.ofSeconds(5)));

        assertEquals("advisories", response.text());
        assertEquals("Bearer token", upstream.requests.getFirst().get("authorization"));
        assertEquals(PROXY_LOGIN, proxy.accepted.getFirst().get("proxy-authorization"));
    }

    @Test
    @DisplayName("a redirect from https to http is not followed")
    void noDowngrade() throws Exception {
        var plain = server("http", exchange -> answer(exchange, 200, "for everybody to read"));
        var upstream = server("https", exchange -> redirect(exchange, "http://cdn.invalid/lib.jar"));
        var proxy = new ForwardProxy(Map.of("upstream.invalid", upstream.port(), "cdn.invalid", plain.port()));
        servers.add(proxy);

        assertEquals(List.of("302 "),
                runClient("globally", proxy.port(), "https://upstream.invalid/lib.jar"));
        assertEquals(0, plain.requests.size());
    }

    @Test
    @DisplayName("redirects end after five")
    void redirectLimit() throws Exception {
        var endless = server("http", exchange -> redirect(exchange, "/again"));
        var client = new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0, OutboundProxyProperties.disabled(),
                LocalUpstreams.allowed());

        assertEquals(302, client.fetch("http://127.0.0.1:" + endless.port() + "/", Map.of()).statusCode());
        assertEquals(6, endless.requests.size());
    }

    @ParameterizedTest
    @CsvSource({
        "https://nexus.corp/repo,       https://nexus.corp/other,      true",
        "https://nexus.corp/repo,       https://NEXUS.corp:443/other,  true",
        "http://nexus.corp/repo,        https://nexus.corp/repo,       true",
        "https://nexus.corp/repo,       http://nexus.corp/repo,        false",
        "http://nexus.corp:8081/repo,   https://nexus.corp/repo,       false",
        "https://nexus.corp/repo,       https://nexus.corp:8443/repo,  false",
        "https://nexus.corp/repo,       https://cdn.corp/repo,         false",
        "https://nexus.corp/repo,       https://nexus.corp.evil.example/repo, false",
        "https://nexus.corp/repo,       https://evil.example/nexus.corp, false",
    })
    void isSameServer(String home, String target, boolean expected) {
        assertEquals(expected, UpstreamHttpClient.isSameServer(URI.create(home), URI.create(target)));
    }

    @Test
    void settings_doNotShowPasswordsWhenPrinted() {
        var access = UpstreamAccess.of(repository("https://upstream.invalid/", 3128));

        assertEquals("alice", access.username());
        assertFalse((access + " " + access.httpProxy()).contains("password"), access + " " + access.httpProxy());
    }

    // ── The client, in a process of its own ─────────────────────────────────

    /** The trust store of a JVM is set on its command line. */
    private List<String> runClient(String proxySetting, int proxyPort, String... urls) throws Exception {
        Path output = Files.createTempFile(directory, "client", ".log");
        var command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djavax.net.ssl.trustStore=" + directory.resolve("test.p12"),
                "-Djavax.net.ssl.trustStorePassword=" + STORE_PASSWORD,
                "-cp", System.getProperty("java.class.path"),
                Client.class.getName(), proxySetting, String.valueOf(proxyPort)));
        command.addAll(List.of(urls));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the client hangs");
        assertEquals(0, process.exitValue(), () -> read(output));
        return Files.readAllLines(output).stream()
                .filter(line -> line.startsWith("answer: "))
                .map(line -> line.substring("answer: ".length()))
                .toList();
    }

    static final class Client {

        public static void main(String[] args) throws Exception {
            boolean global = "globally".equals(args[0]);
            int proxyPort = Integer.parseInt(args[1]);
            var client = new RemoteHttpClient(
                    Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0, OutboundProxyProperties.disabled(),
                LocalUpstreams.allowed());
            if (global) {
                client.applyRuntimeConfig(new OutboundProxyProperties(
                        true, "127.0.0.1", proxyPort, "corp", "proxy-password", List.of()));
            }
            String remoteUrl = args[2].substring(0, args[2].lastIndexOf('/') + 1);
            var access = UpstreamAccess.of(repository(remoteUrl, global ? null : proxyPort));
            for (int i = 2; i < args.length; i++) {
                var response = access.fetch(client, args[i], Map.of("Accept", "*/*"));
                String body = response.body() == null ? "" : new String(response.body().readAllBytes());
                System.out.println("answer: " + response.statusCode() + " " + body);
            }
            System.exit(0);
        }
    }

    private static RepositoryConfig repository(String remoteUrl, Integer proxyPort) {
        var settings = new HashMap<String, Object>(Map.of(
                "remoteUrl", remoteUrl, "username", "alice", "password", "upstream-password"));
        if (proxyPort != null) {
            settings.put("httpProxy", Map.of(
                    "host", "127.0.0.1", "port", proxyPort, "username", "corp", "password", "proxy-password"));
        }
        return new RepositoryConfig(UUID.randomUUID(), "private", "maven2", RepositoryType.PROXY, true, "default",
                Map.of("proxy", settings));
    }

    // ── Servers ─────────────────────────────────────────────────────────────

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private record Server(HttpServer http, List<Map<String, String>> requests) implements AutoCloseable {

        int port() {
            return http.getAddress().getPort();
        }

        @Override
        public void close() {
            http.stop(0);
        }
    }

    private Server server(String scheme, Handler handler) throws Exception {
        var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        HttpServer http;
        if ("https".equals(scheme)) {
            var https = HttpsServer.create(address, 0);
            https.setHttpsConfigurator(new HttpsConfigurator(serverCertificate()));
            http = https;
        } else {
            http = HttpServer.create(address, 0);
        }
        List<Map<String, String>> requests = new CopyOnWriteArrayList<>();
        http.createContext("/", exchange -> {
            var headers = new HashMap<String, String>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), values.getFirst()));
            requests.add(headers);
            handler.handle(exchange);
            exchange.close();
        });
        http.start();
        var server = new Server(http, requests);
        servers.add(server);
        return server;
    }

    private static SSLContext serverCertificate() throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(directory.resolve("test.p12"))) {
            store.load(in, STORE_PASSWORD.toCharArray());
        }
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, STORE_PASSWORD.toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (status == 401) {
            exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"upstream\"");
        }
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(302, -1);
    }

    /** Knows the way to the servers above, for those who can log in. */
    private static final class ForwardProxy implements AutoCloseable {

        private final ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final Map<String, Integer> ports;
        private final List<Map<String, String>> accepted = new CopyOnWriteArrayList<>();
        private final List<Map<String, String>> refused = new CopyOnWriteArrayList<>();

        ForwardProxy(Map<String, Integer> ports) throws IOException {
            this.ports = ports;
            Thread.ofVirtual().start(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        Thread.ofVirtual().start(() -> serve(client));
                    } catch (IOException e) {
                        return;
                    }
                }
            });
        }

        int port() {
            return socket.getLocalPort();
        }

        private void serve(Socket client) {
            try (client) {
                String[] head = readHead(client.getInputStream()).split("\r\n");
                var headers = new HashMap<String, String>();
                var forwarded = new StringBuilder();
                for (int i = 1; i < head.length; i++) {
                    String[] header = head[i].split(": ?", 2);
                    headers.put(header[0].toLowerCase(), header[1]);
                    if (!header[0].toLowerCase().startsWith("proxy-") && !"connection".equalsIgnoreCase(header[0])) {
                        forwarded.append(head[i]).append("\r\n");
                    }
                }
                OutputStream out = client.getOutputStream();
                if (!PROXY_LOGIN.equals(headers.get("proxy-authorization"))) {
                    refused.add(headers);
                    out.write(("HTTP/1.1 407 Login\r\nProxy-Authenticate: Basic realm=\"company\"\r\n"
                            + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    return;
                }
                accepted.add(headers);
                String[] request = head[0].split(" ");
                boolean tunnel = "CONNECT".equals(request[0]);
                URI target = URI.create(tunnel ? "https://" + request[1] : request[1]);
                try (var server = new Socket(InetAddress.getLoopbackAddress(), ports.get(target.getHost()))) {
                    if (tunnel) {
                        out.write("HTTP/1.1 200 Connected\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else {
                        String path = target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
                        server.getOutputStream().write((request[0] + " " + path + " HTTP/1.1\r\n" + forwarded
                                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    }
                    Thread back = Thread.ofVirtual().start(() -> copy(server, client));
                    if (tunnel) {
                        copy(client, server);
                    }
                    back.join();
                }
            } catch (IOException | InterruptedException e) {
                // The client sees a broken connection, and the test its answer.
            }
        }

        private static void copy(Socket from, Socket to) {
            try {
                from.getInputStream().transferTo(to.getOutputStream());
                to.shutdownOutput();
            } catch (IOException e) {
                // closed
            }
        }

        private static String readHead(InputStream in) throws IOException {
            var head = new ByteArrayOutputStream();
            while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                int next = in.read();
                if (next < 0) {
                    throw new IOException("closed");
                }
                head.write(next);
            }
            return head.toString(StandardCharsets.ISO_8859_1);
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static <T> List<T> concat(List<T> one, List<T> other) {
        var all = new ArrayList<>(one);
        all.addAll(other);
        return all;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return e.toString();
        }
    }
}
