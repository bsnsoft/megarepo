package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the global outbound proxy configuration of {@link RemoteHttpClient}
 * ({@code megarepo.outbound-proxy.*}). What it does to connections is tested in
 * {@link OutboundProxyAuthIntegrationTest}, {@link UpstreamLoginTest} and
 * {@link UpstreamHttpClientTest}.
 */
class RemoteHttpClientOutboundProxyTest {

    private final OutboundNetwork network = new OutboundNetwork();

    private RemoteHttpClient newClient(OutboundProxyProperties props) {
        return new RemoteHttpClient(
                Duration.ofSeconds(5), Duration.ofSeconds(5), "MegaRepo/test", 0, props, network);
    }

    private OutboundProxy proxy() {
        return network.current().proxy().orElseThrow();
    }

    @Test
    void disabled_leavesTheChoiceToTheJvm() {
        newClient(OutboundProxyProperties.disabled());

        // No proxy of our own -> JDK default applies (JAVA_TOOL_OPTIONS keeps working)
        assertTrue(network.current().proxy().isEmpty());
    }

    @Test
    void enabled_appliesToTheWholeInstance() {
        newClient(new OutboundProxyProperties(true, "proxy.corp.example.com", 3128, null, null, List.of()));

        assertEquals("proxy.corp.example.com", proxy().host());
        assertEquals(3128, proxy().port());
        assertFalse(proxy().hasLogin());
    }

    @Test
    void enabled_nonProxyHostsBypassTheProxy() {
        newClient(new OutboundProxyProperties(
                true, "proxy.corp.example.com", 3128, "user", "secret",
                List.of("localhost", "*.internal.example.com", ".corp")));

        assertTrue(proxy().hasLogin());
        assertTrue(proxy().isBypassedFor("localhost"));
        assertTrue(proxy().isBypassedFor("nexus.internal.example.com"));
        assertTrue(proxy().isBypassedFor("nexus.corp"));
        assertFalse(proxy().isBypassedFor("corp.example"));
        assertFalse(proxy().isBypassedFor("repo1.maven.org"));
    }

    @Test
    void enabled_withoutHost_failsFastWithClearMessage() {
        var props = new OutboundProxyProperties(true, "", 3128, null, null, List.of());
        var ex = assertThrows(IllegalStateException.class, () -> newClient(props));
        assertTrue(ex.getMessage().contains("megarepo.outbound-proxy.host"));
    }

    @Test
    void applyRuntimeConfig_replacesTheProxy() {
        RemoteHttpClient client = newClient(OutboundProxyProperties.disabled());

        client.applyRuntimeConfig(new OutboundProxyProperties(
                true, "ui-proxy.example.com", 3128, "user", "secret", List.of()));
        assertEquals("ui-proxy.example.com", proxy().host());

        client.applyRuntimeConfig(OutboundProxyProperties.disabled());
        assertTrue(network.current().proxy().isEmpty());
    }

    @Test
    void passwordIsNotPrinted() {
        assertFalse(new OutboundProxy("proxy", 3128, "user", "secret", List.of()).toString().contains("secret"));
    }
}
