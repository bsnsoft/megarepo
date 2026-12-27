package de.bsnsoft.megarepo.repository.network;

import de.bsnsoft.megarepo.core.network.IpNetwork;

import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Which reverse proxies are believed if nobody has said anything: the ones of the installations
 * the documentation describes.
 *
 * <ul>
 *   <li>nginx on the same machine: this machine.
 *   <li>nginx next to MegaRepo in Docker Compose, or on the host in front of a published port:
 *       the network of the container. Only other containers and the host are in it; clients that
 *       use the published port keep their own address.
 *   <li>An ingress in Kubernetes: private addresses. The pods of an ingress can be anywhere in
 *       the cluster, and a service is not reachable from outside of it.
 * </ul>
 *
 * <p>Not private networks in general: on a plain server those are the clients.
 */
final class ReverseProxies {

    private static final List<IpNetwork> THIS_MACHINE = Stream.of("127.0.0.0/8", "::1").map(IpNetwork::parse).toList();
    private static final List<IpNetwork> PRIVATE = Stream.of(
                    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "fc00::/7")
            .map(IpNetwork::parse).toList();

    /** Interfaces a machine has when it runs containers, rather than being one. */
    private static final List<String> HOST_INTERFACES = List.of("docker", "br-", "podman", "cni", "virbr");

    private ReverseProxies() {}

    static List<IpNetwork> trustedByDefault() {
        boolean container = Files.exists(Path.of("/.dockerenv")) || Files.exists(Path.of("/run/.containerenv"));
        return trustedByDefault(System.getenv(), container, interfaces());
    }

    /** @param interfaces the networks this process is in, by the name of the interface */
    static List<IpNetwork> trustedByDefault(
            Map<String, String> environment, boolean container, Map<String, List<IpNetwork>> interfaces) {
        var trusted = new ArrayList<>(THIS_MACHINE);
        // With the network of the host, "the network of the container" is the company network.
        boolean hostNetwork = interfaces.keySet().stream().anyMatch(name -> HOST_INTERFACES.stream().anyMatch(name::startsWith));
        if (environment.containsKey("KUBERNETES_SERVICE_HOST")) {
            trusted.addAll(PRIVATE);
        } else if (container && !hostNetwork) {
            interfaces.values().forEach(trusted::addAll);
        }
        return List.copyOf(trusted);
    }

    private static Map<String, List<IpNetwork>> interfaces() {
        var found = new java.util.TreeMap<String, List<IpNetwork>>();
        try {
            NetworkInterface.networkInterfaces().forEach(card -> {
                var networks = new ArrayList<IpNetwork>();
                for (InterfaceAddress address : card.getInterfaceAddresses()) {
                    InetAddress own = address.getAddress();
                    if (!own.isLoopbackAddress() && !own.isLinkLocalAddress()) {
                        networks.add(IpNetwork.around(own, address.getNetworkPrefixLength()));
                    }
                }
                found.put(card.getName(), networks);
            });
        } catch (SocketException e) {
            // Then it is this machine only.
        }
        return found;
    }
}
