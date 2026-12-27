package de.bsnsoft.megarepo.core.network;

import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * How MegaRepo reaches other servers: through which proxy, at which addresses, and with which
 * certificates. The one place every outgoing connection takes this from, whatever it is for.
 *
 * <p>All of it can change while the application runs. Ask {@link #current()} for every
 * connection, or notice that its result is another object than last time and rebuild what was
 * made from it. Nothing else has to happen for a change to take effect.
 *
 * <p>Until the settings have been read from the database this is what the JVM would do by
 * itself, without private networks.
 */
@Component
public class OutboundNetwork {

    /**
     * What applies at a moment. Never changes; a new setting makes a new object.
     *
     * @param proxy      empty for none. Then {@code -Dhttp.proxyHost} and its like still apply
     * @param addresses  where connections may go that are made on behalf of others
     * @param approvedProxies the forward proxies of single repositories, as {@code host:port},
     *                   that may be anywhere. All others have to be at an allowed address
     * @param sslContext trusts the certificates of the JVM and the added ones
     */
    public record Settings(
            Optional<OutboundProxy> proxy,
            AddressPolicy addresses,
            Set<String> approvedProxies,
            SSLContext sslContext) {

        public boolean isApprovedProxy(String host, int port) {
            return proxy.filter(instance -> instance.host().equalsIgnoreCase(host) && instance.port() == port).isPresent()
                    || approvedProxies.contains(host.toLowerCase(Locale.ROOT) + ":" + port);
        }
    }

    private volatile Settings current = new Settings(
            Optional.empty(), AddressPolicy.publicOnly(), Set.of(), OutboundTrust.sslContext(List.of()));

    public Settings current() {
        return current;
    }

    /** @param proxy {@code null} for none */
    public synchronized void useProxy(OutboundProxy proxy) {
        if (!current.proxy().equals(Optional.ofNullable(proxy))) {
            current = new Settings(
                    Optional.ofNullable(proxy), current.addresses(), current.approvedProxies(), current.sslContext());
        }
    }

    public synchronized void useAddresses(AddressPolicy addresses, Set<String> approvedProxies) {
        current = new Settings(current.proxy(), addresses, Set.copyOf(approvedProxies), current.sslContext());
    }

    /**
     * Replaces the added certificates. TLS sessions agreed on with the previous ones are not
     * resumed, so a removed certificate is not accepted any more from now on.
     */
    public synchronized void trust(Collection<X509Certificate> certificates) {
        current = new Settings(
                current.proxy(), current.addresses(), current.approvedProxies(), OutboundTrust.sslContext(certificates));
    }
}
