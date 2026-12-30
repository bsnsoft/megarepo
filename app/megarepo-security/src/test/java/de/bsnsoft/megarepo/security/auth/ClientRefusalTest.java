package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.core.format.RefusedUpload;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** With a real Tomcat: it has a say in when a connection ends. */
@Timeout(20)
class ClientRefusalTest {

    private static final Duration LIMIT = Duration.ofMillis(500);

    private final CountDownLatch answered = new CountDownLatch(1);
    private WebServer server;

    @BeforeEach
    void start() {
        var factory = new TomcatServletWebServerFactory(0);
        factory.setAddress(InetAddress.getLoopbackAddress());
        factory.addEngineValves(new RefusedUploadValve());
        // For a single read; the application has 10 seconds.
        factory.addConnectorCustomizers(connector -> connector.setProperty("connectionTimeout", "300"));
        server = factory.getWebServer(context -> context.addServlet("refusing", new HttpServlet() {
            @Override
            protected void doPut(HttpServletRequest request, HttpServletResponse response) throws IOException {
                RefusedUpload.drain(request, response, LIMIT);
                answered.countDown();
                ClientRefusal.write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "The password is wrong");
            }
        }).addMapping("/"));
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    /** One byte now and then keeps every timeout of a single read from passing. */
    @Test
    @DisplayName("a refused client that sends slowly is told the reason and does not keep the connection")
    void slowUpload() throws Exception {
        try (var connection = startUpload(1_000_000)) {
            var sender = Thread.ofVirtual().start(() -> dripInto(connection, 0));

            assertThat(answered.await(10, TimeUnit.SECONDS)).as("it stops reading").isTrue();
            assertThat(new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 401").contains("Connection: close", "The password is wrong");
            sender.interrupt();
        }
    }

    /** Tomcat answers 408 by itself when a read has timed out. What matters is that it is over then. */
    @Test
    @DisplayName("nor does one that goes on after a pause")
    void pausedUpload() throws Exception {
        try (var connection = startUpload(1_000_000)) {
            var sender = Thread.ofVirtual().start(() -> dripInto(connection, 400));

            assertThat(new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 408");
            sender.interrupt();
        }
    }

    @Test
    @DisplayName("one that is done in time can go on with the same connection")
    void fastUpload() throws Exception {
        try (var connection = startUpload(20 << 20)) {
            connection.getOutputStream().write(new byte[20 << 20]);
            connection.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".getBytes());

            assertThat(new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 401").contains("The password is wrong", "HTTP/1.1 405");
        }
    }

    private Socket startUpload(int length) throws IOException {
        var connection = new Socket(InetAddress.getLoopbackAddress(), server.getPort());
        connection.setSoTimeout(10_000);
        connection.getOutputStream().write(
                ("PUT /file HTTP/1.1\r\nHost: x\r\nContent-Length: " + length + "\r\n\r\n").getBytes());
        return connection;
    }

    private static void dripInto(Socket connection, int pause) {
        try {
            Thread.sleep(pause);
            while (true) {
                connection.getOutputStream().write('x');
                Thread.sleep(50);
            }
        } catch (IOException | InterruptedException e) {
            // The server has hung up, or the test is over.
        }
    }
}
