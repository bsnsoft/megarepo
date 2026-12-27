package de.bsnsoft.megarepo.app.network;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.app.migration.NexusMigrationRequest;
import de.bsnsoft.megarepo.app.migration.NexusMigrationService;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.repository.nvd.NvdApiClient;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What is no proxy repository used to connect directly, which a company network does not let out. */
@Timeout(30)
class OutboundProxyEverywhereTest {

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private ServerSocket proxy;
    private RemoteHttpClient client;

    @BeforeEach
    void startProxy() throws IOException {
        proxy = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            while (!proxy.isClosed()) {
                try (var connection = proxy.accept()) {
                    var in = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                    String target = in.readLine();
                    String login = "without a login";
                    for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
                        login = line.startsWith("Proxy-Authorization: Basic ") ? "with the login" : login;
                    }
                    requests.add(target + " " + login);
                    connection.getOutputStream().write("HTTP/1.1 503 Lunch\r\nContent-Length: 0\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                } catch (IOException e) {
                    // Closed.
                }
            }
        });
        client = new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo", 0, OutboundProxyProperties.disabled(),
                new OutboundNetwork());
        client.applyRuntimeConfig(new OutboundProxyProperties(
                true, "127.0.0.1", proxy.getLocalPort(), "corp", "password", List.of()));
    }

    @AfterEach
    void stopProxy() throws IOException {
        proxy.close();
    }

    @Test
    @DisplayName("the NVD feed goes through the outbound proxy, with its login")
    void nvd() {
        var nvd = new NvdApiClient(client, new ObjectMapper());

        assertThatThrownBy(() -> nvd.fetchPage(0, 10, null, null, null)).isInstanceOf(Exception.class);

        assertThat(requests).isNotEmpty()
                .allMatch("CONNECT services.nvd.nist.gov:443 HTTP/1.1 with the login"::equals);
    }

    @Test
    @DisplayName("so does the import from Nexus")
    void nexus() {
        var migration = new NexusMigrationService(new ObjectMapper(), null, null, null, null, client);

        assertThatThrownBy(() -> migration.preview(
                new NexusMigrationRequest("https://nexus.corp.example", "admin", "password")))
                .hasMessageContaining("proxy");

        assertThat(requests).isNotEmpty().allMatch("CONNECT nexus.corp.example:443 HTTP/1.1 with the login"::equals);
    }
}
