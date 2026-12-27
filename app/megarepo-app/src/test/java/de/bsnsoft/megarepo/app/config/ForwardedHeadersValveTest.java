package de.bsnsoft.megarepo.app.config;

import com.google.common.net.InetAddresses;
import de.bsnsoft.megarepo.core.network.IpNetwork;
import de.bsnsoft.megarepo.repository.network.NetworkSettingsService;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** With a real Tomcat, which also has the valve that existing installations switch on. */
class ForwardedHeadersValveTest {

    private final NetworkSettingsService settings = mock(NetworkSettingsService.class);
    private List<IpNetwork> trusted = List.of(IpNetwork.parse("127.0.0.0/8"), IpNetwork.parse("10.0.0.0/24"));
    private WebServer server;

    @BeforeEach
    void start() {
        when(settings.isTrustedProxy(any(), anyBoolean())).thenAnswer(call -> isTrusted(call.getArgument(0)));
        when(settings.isListedProxy(any())).thenAnswer(call -> isTrusted(call.getArgument(0)));
        @SuppressWarnings("unchecked")
        ObjectProvider<NetworkSettingsService> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(settings);

        var factory = new TomcatServletWebServerFactory(0);
        factory.setAddress(InetAddress.getLoopbackAddress());
        factory.addEngineValves(new RemoteIpValve());
        new ReverseProxyConfig().forwardedHeaders(provider).customize(factory);
        assertThat(factory.getEngineValves()).noneMatch(RemoteIpValve.class::isInstance);
        server = factory.getWebServer(context -> context.addServlet("echo", new Echo()).addMapping("/"));
        server.start();
    }

    private boolean isTrusted(InetAddress address) {
        return trusted.stream().anyMatch(network -> network.contains(address));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    /** What the application sees of a request. */
    private static final class Echo extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            var forwarded = Collections.list(request.getHeaderNames()).stream()
                    .filter(name -> name.toLowerCase().startsWith("x-") || name.equalsIgnoreCase("Forwarded"))
                    .map(name -> name.toLowerCase() + "=" + Collections.list(request.getHeaders(name)))
                    .sorted().toList();
            response.getWriter().print(request.getRemoteAddr() + " " + request.getRequestURL() + " "
                    + (request.isSecure() ? "secure" : "plain") + " " + String.join(" ", forwarded));
        }
    }

    private String seen(String host, String... headers) throws IOException {
        try (var socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            String request = "GET / HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n"
                    + String.join("", List.of(headers).stream().map(header -> header + "\r\n").toList()) + "\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return answer.substring(answer.indexOf("\r\n\r\n") + 4).trim();
        }
    }

    @Test
    @DisplayName("without headers nothing changes")
    void direct() throws IOException {
        assertThat(seen("repo.example:8080")).isEqualTo("127.0.0.1 http://repo.example:8080/ plain");
    }

    @Test
    @DisplayName("nobody but a trusted proxy can say who the client is and how it got here")
    void untrusted() throws IOException {
        trusted = List.of();
        assertThat(seen("repo.example:8080",
                        "X-Forwarded-For: 192.0.2.1", "X-Forwarded-Proto: https", "X-Forwarded-Host: evil.example",
                        "X-Forwarded-Port: 1", "X-Real-IP: 192.0.2.1", "Forwarded: for=192.0.2.1",
                        "X-Forwarded-Prefix: /evil"))
                .isEqualTo("127.0.0.1 http://repo.example:8080/ plain");
    }

    @Test
    @DisplayName("nginx as in the documentation: address and scheme of the client")
    void documentedNginx() throws IOException {
        assertThat(seen("repo.example", "X-Real-IP: 192.0.2.7", "X-Forwarded-For: 192.0.2.7", "X-Forwarded-Proto: https"))
                .isEqualTo("192.0.2.7 https://repo.example/ secure x-forwarded-for=[192.0.2.7] x-forwarded-proto=[https]");
    }

    @ParameterizedTest(name = "{0}, port {1}, proto {2}, Host {3}: {4}")
    @CsvSource(nullValues = "-", value = {
        "repo.example:8443, -,    https, megarepo:8081, https://repo.example:8443/",
        "repo.example,      8443, https, megarepo:8081, https://repo.example:8443/",
        "repo.example,      -,    https, megarepo:8081, https://repo.example/",
        "repo.example,      -,    http,  megarepo:8081, http://repo.example/",
        "-,                 -,    https, repo.example:8443, https://repo.example:8443/",
        "-,                 443,  https, repo.example,  https://repo.example/",
        "-,                 -,    -,     repo.example:81, http://repo.example:81/",
        "[2001:db8::1]:8443, -,   https, megarepo,      https://[2001:db8::1]:8443/",
        "evil/path,         -,    https, repo.example,  https://repo.example/",
        "repo.example,      99x,  ftp,   megarepo,      http://repo.example/"
    })
    void address(String host, String port, String proto, String hostHeader, String expected) throws IOException {
        var headers = new java.util.ArrayList<>(List.of("X-Forwarded-For: 192.0.2.7"));
        if (host != null) {
            headers.add("X-Forwarded-Host: " + host);
        }
        if (port != null) {
            headers.add("X-Forwarded-Port: " + port);
        }
        if (proto != null) {
            headers.add("X-Forwarded-Proto: " + proto);
        }
        assertThat(seen(hostHeader, headers.toArray(String[]::new))).startsWith("192.0.2.7 " + expected + " ");
    }

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource(delimiter = '|', value = {
        "192.0.2.7|192.0.2.7",
        "1.2.3.4, 192.0.2.7|192.0.2.7", // the first one is what the client claims
        "1.2.3.4, 192.0.2.7, 10.0.0.5|192.0.2.7", // two proxies in a row
        "10.0.0.5, 10.0.0.6|10.0.0.5",
        "192.0.2.7:51234|192.0.2.7",
        "[2001:db8::9]:51234|2001:db8::9",
        "2001:db8::9|2001:db8::9",
        "nonsense|127.0.0.1",
        "192.0.2.7, unknown|127.0.0.1"
    })
    void client(String forwardedFor, String expected) throws IOException {
        assertThat(seen("repo.example", "X-Forwarded-For: " + forwardedFor))
                .isEqualTo(expected + " http://repo.example/ plain x-forwarded-for=["
                        + InetAddresses.toAddrString(InetAddresses.forString(expected)) + "]");
    }

    @Test
    @DisplayName("several X-Forwarded-For lines are one list")
    void severalLines() throws IOException {
        assertThat(seen("repo.example", "X-Forwarded-For: 1.2.3.4", "X-Forwarded-For: 192.0.2.7"))
                .startsWith("192.0.2.7 ").endsWith("x-forwarded-for=[192.0.2.7]");
    }
}
