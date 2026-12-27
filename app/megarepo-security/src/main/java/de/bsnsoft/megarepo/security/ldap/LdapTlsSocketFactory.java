package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;

import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.NoSuchAlgorithmException;

/**
 * Lets connections to LDAP servers trust the certificates added in the UI.
 *
 * <p>JNDI takes the name of a class and calls {@link #getDefault()} on it for every connection,
 * hence the static field. It checks the host name of the certificate by itself.
 */
public final class LdapTlsSocketFactory extends SocketFactory {

    private static volatile OutboundNetwork network;

    private final SocketFactory delegate;

    private LdapTlsSocketFactory(SocketFactory delegate) {
        this.delegate = delegate;
    }

    static void use(OutboundNetwork settings) {
        network = settings;
    }

    /** Called by JNDI. */
    public static SocketFactory getDefault() {
        try {
            OutboundNetwork settings = network;
            SSLContext context = settings == null ? SSLContext.getDefault() : settings.current().sslContext();
            return new LdapTlsSocketFactory(context.getSocketFactory());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Socket createSocket() throws IOException {
        return delegate.createSocket();
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return delegate.createSocket(host, port);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return delegate.createSocket(host, port, localHost, localPort);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return delegate.createSocket(host, port);
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
            throws IOException {
        return delegate.createSocket(address, port, localAddress, localPort);
    }
}
