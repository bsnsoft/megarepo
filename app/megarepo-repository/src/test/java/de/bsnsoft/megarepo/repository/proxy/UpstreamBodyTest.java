package de.bsnsoft.megarepo.repository.proxy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What happens to a response body whose upstream misbehaves after the headers.
 *
 * <p>The upstream is a bare socket, because the point is to do what no HTTP server
 * library lets a handler do: stop in the middle, or hang up early.
 */
@Timeout(30)
class UpstreamBodyTest {

    private static final Duration READ_TIMEOUT = Duration.ofMillis(300);

    private final RemoteHttpClient client = new RemoteHttpClient(
            Duration.ofSeconds(5), READ_TIMEOUT, "MegaRepo/test", 0, OutboundProxyProperties.disabled(), LocalUpstreams.allowed());

    /** Waits for the answer to start, once, for as long as the group has patience. */
    @Test
    void silentUpstream_requestInAHurry_givesUpAfterItsPatience() throws Exception {
        var patientClient = new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(20), "MegaRepo/test", 1, OutboundProxyProperties.disabled(),
                LocalUpstreams.allowed());
        var testOver = new CountDownLatch(1);
        try (var upstream = new Upstream(out -> testOver.await(20, TimeUnit.SECONDS))) {
            long start = System.nanoTime();

            UpstreamPatience.limitedTo(READ_TIMEOUT, () ->
                    assertThrows(UpstreamTooSlowException.class, () -> patientClient.fetch(upstream.url(), Map.of())));

            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
        } finally {
            testOver.countDown();
        }
    }

    @Test
    void bodyThatStopsArriving_timesOut() throws Exception {
        var testOver = new CountDownLatch(1);
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n");
            out.write(new byte[400]);
            out.flush();
            testOver.await(20, TimeUnit.SECONDS);
        })) {
            InputStream body = client.fetch(upstream.url(), Map.of()).body();
            long start = System.nanoTime();

            var error = assertThrows(UpstreamTimeoutException.class, body::readAllBytes);

            assertTrue(error.getMessage().contains("after 400 bytes"), error.getMessage());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
        } finally {
            testOver.countDown();
        }
    }

    @Test
    void bodyWithoutLengthThatStopsArriving_timesOut_insteadOfLookingComplete() throws Exception {
        var testOver = new CountDownLatch(1);
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n190\r\n");
            out.write(new byte[400]);
            write(out, "\r\n");
            testOver.await(20, TimeUnit.SECONDS);
        })) {
            InputStream body = client.fetch(upstream.url(), Map.of()).body();

            assertThrows(UpstreamTimeoutException.class, body::readAllBytes);
        } finally {
            testOver.countDown();
        }
    }

    @Test
    void slowButSteadyBody_isNotCutOff() throws Exception {
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n");
            // One second in total, more than three times the read timeout
            for (int i = 0; i < 10; i++) {
                out.write(new byte[100]);
                out.flush();
                Thread.sleep(100);
            }
        })) {
            assertEquals(1000, client.fetch(upstream.url(), Map.of()).body().readAllBytes().length);
        }
    }

    @Test
    void slowConsumer_isNotTheUpstreamsFault() throws Exception {
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n");
            out.write(new byte[1000]);
            out.flush();
        })) {
            try (InputStream body = client.fetch(upstream.url(), Map.of()).body()) {
                assertEquals(100, body.readNBytes(100).length);
                Thread.sleep(READ_TIMEOUT.toMillis() * 2);
                assertEquals(900, body.readAllBytes().length);
            }
        }
    }

    @Test
    void connectionClosedEarly_isAnError() throws Exception {
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n");
            out.write(new byte[400]);
        })) {
            InputStream body = client.fetch(upstream.url(), Map.of()).body();
            assertThrows(IOException.class, body::readAllBytes);
        }
    }

    @Test
    void truncatedGzip_isAnError() throws Exception {
        byte[] compressed = gzip(new byte[100_000]);
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nConnection: close\r\n\r\n");
            out.write(compressed, 0, compressed.length / 2);
        })) {
            InputStream body = client.fetch(upstream.url(), Map.of()).body();
            assertThrows(IOException.class, body::readAllBytes);
        }
    }

    @Test
    void completeGzip_isInflated() throws Exception {
        byte[] compressed = gzip("hello".getBytes(StandardCharsets.UTF_8));
        try (var upstream = new Upstream(out -> {
            write(out, "HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: " + compressed.length + "\r\n\r\n");
            out.write(compressed);
        })) {
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8),
                    client.fetch(upstream.url(), Map.of()).body().readAllBytes());
        }
    }

    /** Some servers mark every response as gzip, also a 404 without any body. */
    @Test
    void emptyErrorResponseMarkedAsGzip_keepsItsStatus() throws Exception {
        try (var upstream = new Upstream(out ->
                write(out, "HTTP/1.1 404 Not Found\r\nContent-Encoding: gzip\r\nContent-Length: 0\r\n\r\n"))) {
            assertEquals(404, client.fetch(upstream.url(), Map.of()).statusCode());
        }
    }

    private static byte[] gzip(byte[] content) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(content);
        }
        return bytes.toByteArray();
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    @FunctionalInterface
    private interface Script {
        void answer(OutputStream out) throws Exception;
    }

    /** Accepts one connection, reads the request, runs the script, closes. */
    private static final class Upstream implements AutoCloseable {

        private final ServerSocket server;

        Upstream(Script script) throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var thread = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    var request = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                    for (String line = request.readLine(); line != null && !line.isEmpty(); ) {
                        line = request.readLine();
                    }
                    script.answer(socket.getOutputStream());
                } catch (Exception ignored) {
                    // The client gave up, which is what half of these tests are about.
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort() + "/lib.jar";
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
