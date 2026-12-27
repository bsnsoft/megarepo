package de.bsnsoft.megarepo.app;

import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A forward proxy with a login that is set in the UI has to work for {@code https://}
 * upstreams. The JDK decides once per process whether it may, when the first HTTP client is
 * built. So this needs a process of its own.
 */
class ForwardProxyLoginTest {

    @Test
    @DisplayName("the login for a proxy configured at runtime is sent for https upstreams")
    void loginForHttps() throws Exception {
        try (var proxy = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            proxy.setSoTimeout(60_000);
            Process process = new ProcessBuilder(
                            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-cp", System.getProperty("java.class.path"),
                            Client.class.getName(), String.valueOf(proxy.getLocalPort()))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            try {
                assertThat(answerWith407(proxy)).startsWith("CONNECT upstream.example:443");
                assertThat(answerWith407(proxy)).anyMatch(line -> line.startsWith("Proxy-Authorization: Basic "));
            } finally {
                process.destroy();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    private static List<String> answerWith407(ServerSocket proxy) throws IOException {
        try (var connection = proxy.accept()) {
            var in = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
            var request = new ArrayList<String>();
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                request.add(line.startsWith("CONNECT ") ? line.replace(" HTTP/1.1", "") : line);
            }
            connection.getOutputStream().write(("HTTP/1.1 407 Login\r\nProxy-Authenticate: Basic realm=\"company\"\r\n"
                            + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return request;
        }
    }

    /** What the application does: start without a proxy, then apply the settings from the UI. */
    static class Client {
        public static void main(String[] args) throws Exception {
            Class.forName(MegaRepoApplication.class.getName());
            var client = new RemoteHttpClient(
                    Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo", 0, OutboundProxyProperties.disabled());
            client.applyRuntimeConfig(new OutboundProxyProperties(
                    true, "127.0.0.1", Integer.parseInt(args[0]), "corp", "password", List.of()));
            client.fetch("https://upstream.example/", Map.of());
        }
    }
}
