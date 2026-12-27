package de.bsnsoft.megarepo.core.network;

import com.google.common.net.InetAddresses;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * A range of IP addresses such as {@code 10.0.0.0/8}, or a single one.
 *
 * <p>Parsing never asks the DNS: a host name is an error, not a lookup.
 */
public final class IpNetwork {

    private final InetAddress network;
    private final int prefix;

    private IpNetwork(InetAddress address, int prefix) {
        this.network = masked(address, prefix);
        this.prefix = prefix;
    }

    /** @throws IllegalArgumentException if this is neither an address nor {@code address/prefix} */
    public static IpNetwork parse(String text) {
        String value = text == null ? "" : text.trim();
        int slash = value.indexOf('/');
        try {
            InetAddress address = InetAddresses.forString(slash < 0 ? value : value.substring(0, slash));
            int bits = address.getAddress().length * 8;
            int prefix = slash < 0 ? bits : Integer.parseInt(value.substring(slash + 1));
            if (prefix >= 0 && prefix <= bits) {
                return new IpNetwork(address, prefix);
            }
        } catch (IllegalArgumentException e) {
            // Reported below, in words that name both forms.
        }
        throw new IllegalArgumentException(
                "'" + value + "' is not an IP address or a network such as 10.0.0.0/8");
    }

    /** The network with this many leading bits that the address is in. */
    public static IpNetwork around(InetAddress address, int prefix) {
        return new IpNetwork(address, Math.min(prefix, address.getAddress().length * 8));
    }

    public boolean contains(InetAddress address) {
        return address.getAddress().length == network.getAddress().length
                && masked(address, prefix).equals(network);
    }

    /** Whether the two have at least one address in common. */
    public boolean overlaps(IpNetwork other) {
        return prefix <= other.prefix ? contains(other.network) : other.contains(network);
    }

    public int prefix() {
        return prefix;
    }

    private static InetAddress masked(InetAddress address, int prefix) {
        byte[] bytes = address.getAddress();
        for (int i = 0; i < bytes.length; i++) {
            int kept = Math.clamp(prefix - i * 8L, 0, 8);
            bytes[i] &= (byte) (0xFF00 >> kept);
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // Only for a wrong number of bytes.
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof IpNetwork that && prefix == that.prefix && network.equals(that.network);
    }

    @Override
    public int hashCode() {
        return 31 * network.hashCode() + prefix;
    }

    /** The form {@link #parse} reads. A single address is written without a prefix. */
    @Override
    public String toString() {
        String address = InetAddresses.toAddrString(network);
        return prefix == network.getAddress().length * 8 ? address : address + "/" + prefix;
    }
}
