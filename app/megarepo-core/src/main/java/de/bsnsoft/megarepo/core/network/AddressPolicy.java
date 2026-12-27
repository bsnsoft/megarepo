package de.bsnsoft.megarepo.core.network;

import com.google.common.net.InetAddresses;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which addresses MegaRepo connects to when it fetches something for others.
 *
 * <p>The URL of an upstream comes from whoever may create a repository, and from there on
 * the upstream decides: with redirects, with links in its metadata, and with its DNS. So the
 * question is not what a URL looks like but which address a connection goes to, and it is
 * asked for every single connection.
 *
 * <ul>
 *   <li>Public addresses are allowed.
 *   <li>Private networks are allowed if the operator has listed them.
 *   <li>This machine, its local link and the metadata services of cloud providers never are.
 *       Everything there takes the caller for a local process and trusts it.
 * </ul>
 *
 * <p>Behind a forward proxy it is the proxy that looks up the name and connects. Then only the
 * name can be judged, see {@link #requireAllowedName}.
 */
public final class AddressPolicy {

    /** Looks up a name. {@link InetAddress#getAllByName} outside of tests. */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /**
     * Asked before a private address is refused.
     *
     * @see #askingBeforeRefusal
     */
    @FunctionalInterface
    public interface Exceptions {
        /** @return whether the host may be contacted at this private address after all */
        boolean allow(String host, InetAddress address);
    }

    private enum Kind { PUBLIC, PRIVATE, FORBIDDEN }

    private static final List<IpNetwork> FORBIDDEN = networks(
            "0.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "192.0.0.0/24", "224.0.0.0/4", "240.0.0.0/4",
            "::/128", "::1/128", "fe80::/10", "ff00::/8",
            // Metadata services with an address of their own: Alibaba Cloud, Azure, AWS, Google Cloud.
            "100.100.100.200", "168.63.129.16", "fd00:ec2::254", "fd20:ce::254");

    private static final List<IpNetwork> PRIVATE = networks(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "198.18.0.0/15",
            "fc00::/7", "fec0::/10");

    /** The same places by name, for when a forward proxy does the lookup. */
    private static final Set<String> FORBIDDEN_NAMES = Set.of(
            "localhost", "localhost.localdomain", "localhost6", "localhost6.localdomain6",
            "ip6-localhost", "ip6-loopback",
            "metadata", "metadata.google.internal", "metadata.goog", "instance-data",
            "instance-data.ec2.internal", "metadata.tencentyun.com", "metadata.azure.internal");

    /**
     * Host names never end in a number, so whatever does is meant to be an address, in one of
     * the spellings some resolvers accept: {@code 2130706433}, {@code 0x7f.1}, {@code 127.1}.
     */
    private static final Pattern ADDRESS_LIKE = Pattern.compile("(?:.*\\.)?(?:0x[0-9a-f]*|\\d+)");

    private final List<IpNetwork> allowed;
    private final Resolver resolver;
    private final Exceptions exceptions;
    private final boolean unrestricted;

    private AddressPolicy(
            List<IpNetwork> allowed, Resolver resolver, Exceptions exceptions, boolean unrestricted) {
        this.allowed = allowed;
        this.resolver = resolver;
        this.exceptions = exceptions;
        this.unrestricted = unrestricted;
    }

    /** Public addresses and these private networks. */
    public static AddressPolicy allowing(Collection<IpNetwork> privateNetworks) {
        return new AddressPolicy(
                List.copyOf(privateNetworks), InetAddress::getAllByName, (host, address) -> false, false);
    }

    public static AddressPolicy publicOnly() {
        return allowing(List.of());
    }

    /** No restrictions at all. For tests that have their upstream on this machine. */
    public static AddressPolicy unrestricted() {
        return new AddressPolicy(List.of(), InetAddress::getAllByName, (host, address) -> false, true);
    }

    public AddressPolicy resolvingWith(Resolver other) {
        return new AddressPolicy(allowed, other, exceptions, unrestricted);
    }

    public AddressPolicy askingBeforeRefusal(Exceptions other) {
        return new AddressPolicy(allowed, resolver, other, unrestricted);
    }

    /**
     * Reads an entry of the list of allowed private networks.
     *
     * @throws IllegalArgumentException if it is no network, or one that is never allowed
     */
    public static IpNetwork parsePrivateNetwork(String entry) {
        IpNetwork network = IpNetwork.parse(entry);
        if (PRIVATE.stream().noneMatch(network::overlaps)) {
            throw new IllegalArgumentException(FORBIDDEN.stream().anyMatch(network::overlaps)
                    ? "'" + network + "' cannot be allowed: MegaRepo never connects to this machine, its local link "
                            + "or a cloud metadata service"
                    : "'" + network + "' is not a private network. Public addresses are always allowed");
        }
        return network;
    }

    /** The whole private range an address belongs to, such as {@code 10.0.0.0/8}. */
    public static IpNetwork privateRangeOf(InetAddress address) {
        InetAddress effective = effective(address);
        return PRIVATE.stream()
                .filter(range -> range.contains(effective))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Not a private address: " + address));
    }

    public static boolean isPrivate(InetAddress address) {
        return kindOf(address) == Kind.PRIVATE;
    }

    /** Whether this address can never be allowed. */
    public static boolean isForbidden(InetAddress address) {
        return kindOf(address) == Kind.FORBIDDEN;
    }

    /**
     * Looks up a host to connect to. Connect to one of the returned addresses, not to the name:
     * a second lookup may give another answer than the one that was judged here.
     *
     * @return the addresses that are allowed, at least one
     * @throws UnknownHostException       if there is no such host
     * @throws AddressNotAllowedException if none of its addresses is allowed
     */
    public InetAddress[] resolve(String host) throws UnknownHostException, AddressNotAllowedException {
        InetAddress[] found = resolver.resolve(host);
        InetAddress[] usable = Arrays.stream(found).filter(address -> isAllowed(host, address)).toArray(InetAddress[]::new);
        if (usable.length == 0) {
            if (found.length == 0) {
                throw new UnknownHostException(host);
            }
            boolean canBeAllowed = Arrays.stream(found).anyMatch(AddressPolicy::isPrivate);
            throw new AddressNotAllowedException(host, InetAddresses.toAddrString(found[0]), canBeAllowed);
        }
        return usable;
    }

    /**
     * Judges a host that a forward proxy will look up. An address is judged as such, whatever
     * its spelling; of the names, only those that always mean a forbidden place can be refused.
     */
    public void requireAllowedName(String host) throws AddressNotAllowedException {
        if (unrestricted) {
            return;
        }
        String name = host.toLowerCase(Locale.ROOT);
        if (name.startsWith("[") && name.endsWith("]")) {
            name = name.substring(1, name.length() - 1);
        }
        name = name.replaceFirst("%.*", ""); // the interface, as in fe80::1%eth0
        while (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        if (InetAddresses.isInetAddress(name)) {
            InetAddress address = InetAddresses.forString(name);
            if (!isAllowed(host, address)) {
                throw new AddressNotAllowedException(host, name, isPrivate(address));
            }
        } else if (name.isEmpty() || name.contains(":") || FORBIDDEN_NAMES.contains(name)
                || name.endsWith(".localhost") || ADDRESS_LIKE.matcher(name).matches()) {
            throw new AddressNotAllowedException(host, name, false);
        }
    }

    private boolean isAllowed(String host, InetAddress address) {
        return unrestricted || switch (kindOf(address)) {
            case PUBLIC -> true;
            case PRIVATE -> allowed.stream().anyMatch(network -> network.contains(effective(address)))
                    || exceptions.allow(host, address);
            case FORBIDDEN -> false;
        };
    }

    private static Kind kindOf(InetAddress address) {
        InetAddress effective = effective(address);
        if (FORBIDDEN.stream().anyMatch(network -> network.contains(effective))) {
            return Kind.FORBIDDEN;
        }
        return PRIVATE.stream().anyMatch(network -> network.contains(effective)) ? Kind.PRIVATE : Kind.PUBLIC;
    }

    /** IPv6 has several ways to write an IPv4 address, and gateways that take them at their word. */
    private static InetAddress effective(InetAddress address) {
        if (!(address instanceof Inet6Address v6)) {
            return address;
        }
        byte[] bytes = v6.getAddress();
        boolean nat64 = bytes[0] == 0 && bytes[1] == 0x64 && bytes[2] == (byte) 0xff && bytes[3] == (byte) 0x9b;
        if (nat64) {
            return InetAddresses.fromInteger(
                    (bytes[12] & 0xFF) << 24 | (bytes[13] & 0xFF) << 16 | (bytes[14] & 0xFF) << 8 | bytes[15] & 0xFF);
        }
        return InetAddresses.hasEmbeddedIPv4ClientAddress(v6)
                ? InetAddresses.getEmbeddedIPv4ClientAddress(v6)
                : address;
    }

    private static List<IpNetwork> networks(String... entries) {
        List<IpNetwork> networks = new ArrayList<>();
        for (String entry : entries) {
            networks.add(IpNetwork.parse(entry));
        }
        return List.copyOf(networks);
    }
}
