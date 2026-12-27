package de.bsnsoft.megarepo.repository.network;

import de.bsnsoft.megarepo.core.network.IpNetwork;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ReverseProxiesTest {

    private static final Map<String, List<IpNetwork>> COMPOSE = Map.of(
            "lo", List.of(), "eth0", List.of(IpNetwork.parse("172.18.0.0/16")));
    private static final Map<String, List<IpNetwork>> SERVER = Map.of(
            "lo", List.of(), "eth0", List.of(IpNetwork.parse("10.20.0.0/16")));

    @Test
    @DisplayName("on a server only this machine, not the network the clients are in")
    void server() {
        List<IpNetwork> trusted = ReverseProxies.trustedByDefault(Map.of(), false, SERVER);

        assertThat(contains(trusted, "127.0.0.1")).isTrue();
        assertThat(contains(trusted, "::1")).isTrue();
        assertThat(contains(trusted, "10.20.0.7")).isFalse();
    }

    @Test
    @DisplayName("in a container also its own network, where nginx or the gateway of the host is")
    void container() {
        List<IpNetwork> trusted = ReverseProxies.trustedByDefault(Map.of(), true, COMPOSE);

        assertThat(contains(trusted, "172.18.0.1")).isTrue();
        assertThat(contains(trusted, "172.19.0.1")).isFalse();
        assertThat(contains(trusted, "192.168.1.20")).isFalse();
    }

    @Test
    @DisplayName("a container in the network of the host is like a server")
    void hostNetwork() {
        List<IpNetwork> trusted = ReverseProxies.trustedByDefault(Map.of(), true, Map.of(
                "eth0", List.of(IpNetwork.parse("10.20.0.0/16")), "docker0", List.of(IpNetwork.parse("172.17.0.0/16"))));

        assertThat(contains(trusted, "10.20.0.7")).isFalse();
    }

    @Test
    @DisplayName("in Kubernetes private addresses, because the pods of an ingress are anywhere")
    void kubernetes() {
        List<IpNetwork> trusted = ReverseProxies.trustedByDefault(
                Map.of("KUBERNETES_SERVICE_HOST", "10.96.0.1"), true, SERVER);

        assertThat(contains(trusted, "10.244.3.9")).isTrue();
        assertThat(contains(trusted, "203.0.113.5")).isFalse();
    }

    private static boolean contains(List<IpNetwork> networks, String address) {
        try {
            InetAddress parsed = InetAddress.getByName(address);
            return networks.stream().anyMatch(network -> network.contains(parsed));
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}
