package de.bsnsoft.megarepo.storage.s3;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An S3 server with a certificate of the company, behind a forward proxy with a login. The name
 * of the server exists in the proxy only.
 */
@Timeout(60)
class S3NetworkSettingsTest {

    @TempDir
    private Path temporaryDirectory;

    private static final String PASSWORD = "changeit";

    private final OutboundNetwork network = new OutboundNetwork();
    private final List<String> stored = new CopyOnWriteArrayList<>();
    private final List<String> tunnels = new CopyOnWriteArrayList<>();
    private final AtomicLong received = new AtomicLong();
    private volatile String breakOff;
    private volatile long largeObject;
    private KeyStore certificate;
    private HttpsServer server;
    private ServerSocket proxy;

    @BeforeEach
    void start(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("s3.p12");
        Process keytool = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                        "-genkeypair", "-alias", "s3", "-keyalg", "EC", "-dname", "CN=s3.corp.example",
                        "-ext", "san=dns:s3.corp.example", "-validity", "2", "-storetype", "PKCS12",
                        "-keystore", file.toString(), "-storepass", PASSWORD)
                .redirectErrorStream(true).redirectOutput(directory.resolve("keytool.log").toFile()).start();
        assertThat(keytool.waitFor()).isZero();
        certificate = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            certificate.load(in, PASSWORD.toCharArray());
        }
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(certificate, PASSWORD.toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/", exchange -> {
            String query = String.valueOf(exchange.getRequestURI().getQuery());
            if (breakOff != null && query.contains(breakOff)) {
                breakOff = null;
                exchange.getRequestBody().readNBytes(1000);
                exchange.close();
                return;
            }
            received.addAndGet(exchange.getRequestBody().transferTo(OutputStream.nullOutputStream()));
            stored.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            exchange.getResponseHeaders().add("ETag", "\"1\"");
            if (exchange.getRequestMethod().equals("HEAD")) {
                exchange.getResponseHeaders().add("Content-Length", String.valueOf(largeObject));
            }
            byte[] answer = (exchange.getRequestMethod().equals("POST")
                    ? "<Result><UploadId>1</UploadId><ETag>1</ETag></Result>" : "").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length == 0 ? -1 : answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.setExecutor(task -> Thread.ofVirtual().start(task));
        server.start();

        proxy = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            while (!proxy.isClosed()) {
                try {
                    Socket client = proxy.accept();
                    Thread.ofVirtual().start(() -> tunnel(client));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    @AfterEach
    void stop() throws IOException {
        proxy.close();
        server.stop(0);
    }

    @Test
    @DisplayName("S3 is reached through the proxy, with its login, and with the added certificate")
    void throughTheProxy() throws Exception {
        var store = store(Map.of());
        // Settings that arrive later apply to a blob store that is already in use.
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.getLocalPort(), "corp", "password", List.of()));
        assertThatThrownBy(() -> store.store(content(), Map.of())).hasMessageContaining("PKIX");

        network.trust(List.of((X509Certificate) certificate.getCertificate("s3")));
        store.store(content(), Map.of());

        assertThat(tunnels).isNotEmpty().allMatch("CONNECT s3.corp.example:443"::equals);
        assertThat(stored).hasSize(2).allMatch(request -> request.startsWith("PUT /bucket/"));
    }

    /** The first attempt at the second part ends in the middle, as if the proxy had closed the connection. */
    @Test
    @DisplayName("a large object goes the same way in parts, and a part that breaks off is sent again")
    void inParts() throws Exception {
        network.trust(List.of(certificateOf(certificate)));
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.getLocalPort(), "corp", "password", List.of()));
        long size = MultipartUploads.PART_SIZE * 2 + 1;
        breakOff = "partNumber=2";
        largeObject = size;

        BlobProperties stored = store(Map.of()).write(out -> {
            byte[] block = new byte[1024 * 1024 + 1];
            for (long left = size; left > 0; left -= block.length) {
                out.write(block, 0, (int) Math.min(block.length, left));
            }
        }, "application/zip").properties();

        assertThat(stored.size()).isEqualTo(size);
        assertThat(breakOff).as("has happened").isNull();
        assertThat(tunnels).isNotEmpty().allMatch("CONNECT s3.corp.example:443"::equals);
        assertThat(this.stored.stream().map(request -> request.substring(0, request.indexOf(' '))).toList())
                .as("properties, begin, three parts, complete, and a look at the size")
                .containsExactly("PUT", "POST", "PUT", "PUT", "PUT", "POST", "HEAD");
        assertThat(received).hasValueGreaterThanOrEqualTo(size);
    }

    @Test
    @DisplayName("exceptions of the proxy apply, and a blob store can do without it")
    void withoutTheProxy() {
        network.trust(List.of(certificateOf(certificate)));
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.getLocalPort(), "corp", "password", List.of("*.corp.example")));
        assertThatThrownBy(() -> store(Map.of()).store(content(), Map.of())).isInstanceOf(RuntimeException.class);

        network.useProxy(new OutboundProxy("127.0.0.1", proxy.getLocalPort(), "corp", "password", List.of()));
        assertThatThrownBy(() -> store(Map.of("useOutboundProxy", false)).store(content(), Map.of()))
                .isInstanceOf(RuntimeException.class);

        assertThat(tunnels).isEmpty();
    }

    private S3BlobStore store(Map<String, Object> more) {
        var config = new HashMap<String, Object>(Map.of(
                "bucket", "bucket", "region", "eu-central-1", "accessKeyId", "key", "secretAccessKey", "secret",
                "endpoint", "https://s3.corp.example"));
        config.putAll(more);
        var store = new S3BlobStore("s3", network, new TemporaryFiles(temporaryDirectory));
        store.init(config);
        return store;
    }

    private static X509Certificate certificateOf(KeyStore store) {
        try {
            return (X509Certificate) store.getCertificate("s3");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static InputStream content() {
        return new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8));
    }

    private void tunnel(Socket client) {
        String login = "Proxy-Authorization: Basic "
                + Base64.getEncoder().encodeToString("corp:password".getBytes(StandardCharsets.UTF_8));
        try (client) {
            for (boolean open = false; !open; ) {
                String head = readHead(client.getInputStream());
                open = head.contains(login);
                client.getOutputStream().write((open
                        ? "HTTP/1.1 200 OK\r\n\r\n"
                        : "HTTP/1.1 407 Login\r\nProxy-Authenticate: Basic realm=\"corp\"\r\nContent-Length: 0\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                if (open) {
                    tunnels.add(head.substring(0, head.indexOf(" HTTP/")));
                }
            }
            try (var target = new Socket(InetAddress.getLoopbackAddress(), server.getAddress().getPort())) {
                Thread back = Thread.ofVirtual().start(() -> copy(target, client));
                copy(client, target);
                back.join();
            }
        } catch (IOException | InterruptedException e) {
            // Closed.
        }
    }

    private static void copy(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        } catch (IOException e) {
            // Closed.
        }
    }

    private static String readHead(InputStream in) throws IOException {
        var head = new ByteArrayOutputStream();
        while (!head.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            int next = in.read();
            if (next < 0) {
                throw new IOException("closed");
            }
            head.write(next);
        }
        return head.toString(StandardCharsets.US_ASCII);
    }
}
