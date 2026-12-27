package de.bsnsoft.megarepo.repository.proxy;

import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RemoteHttpClientTest {

    private final RemoteHttpClient client = new RemoteHttpClient(
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            "MegaRepo/1.0-test",
            1,
            OutboundProxyProperties.disabled(),
            LocalUpstreams.allowed());

    @Test
    void httpProxyConfig_convenienceConstructor_setsNullAuth() {
        var config = new RemoteHttpClient.HttpProxyConfig("proxy.example.com", 8080);
        assertEquals("proxy.example.com", config.host());
        assertEquals(8080, config.port());
        assertEquals(null, config.username());
        assertEquals(null, config.password());
    }

    /**
     * Upstream compression: without it metadata would always be transferred raw — an npm packument such as
     * {@code @typescript-eslint/parser} is ~15 MB uncompressed versus ~2.9 MB gzipped
     * (GitHub #1). These tests use a real loopback server, because the behaviour under test is
     * the wire negotiation itself.
     */
    @Test
    void fetch_advertisesGzipAndInflatesCompressedResponse() throws Exception {
        String payload = "{\"name\":\"lodash\",\"versions\":{}}".repeat(200);
        var recordedAcceptEncoding = new java.util.concurrent.atomic.AtomicReference<String>();

        var server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            recordedAcceptEncoding.set(exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            byte[] compressed;
            try (var bytes = new java.io.ByteArrayOutputStream();
                    var gzip = new java.util.zip.GZIPOutputStream(bytes)) {
                gzip.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                gzip.finish();
                compressed = bytes.toByteArray();
            }
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, compressed.length);
            try (var out = exchange.getResponseBody()) {
                out.write(compressed);
            }
        });
        server.start();

        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/pkg";
            RemoteHttpClient.RemoteResponse response = client.fetch(url, java.util.Map.of());

            assertEquals(200, response.statusCode());
            assertEquals("gzip", recordedAcceptEncoding.get(), "gzip must be advertised upstream");

            String body = new String(
                    response.body().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(payload, body, "gzip body must be transparently inflated");

            // The upstream Content-Length described the compressed payload and no longer
            // matches the stream the caller reads.
            assertEquals(-1, response.contentLength());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fetch_uncompressedResponseIsPassedThroughUnchanged() throws Exception {
        String payload = "{\"plain\":true}";

        var server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/plain", exchange -> {
            byte[] bytes = payload.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/plain";
            RemoteHttpClient.RemoteResponse response = client.fetch(url, java.util.Map.of());

            assertEquals(200, response.statusCode());
            assertEquals(
                    payload,
                    new String(response.body().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(payload.length(), response.contentLength());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fetch_forwardsCallerSuppliedHeaders() throws Exception {
        var recordedAccept = new java.util.concurrent.atomic.AtomicReference<String>();

        var server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            recordedAccept.set(exchange.getRequestHeaders().getFirst("Accept"));
            exchange.sendResponseHeaders(200, 2);
            try (var out = exchange.getResponseBody()) {
                out.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        server.start();

        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/pkg";
            client.fetch(url, java.util.Map.of("Accept", "application/vnd.npm.install-v1+json"));

            assertEquals("application/vnd.npm.install-v1+json", recordedAccept.get());
        } finally {
            server.stop(0);
        }
    }
}
