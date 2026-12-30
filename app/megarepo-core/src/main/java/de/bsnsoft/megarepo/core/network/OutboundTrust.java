package de.bsnsoft.megarepo.core.network;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.stream.Stream;

/**
 * Accepts what the JVM accepts, and in addition the certificates an administrator has added.
 *
 * <p>The JVM is asked first and with its own trust manager, so whatever is set up there
 * ({@code -Djavax.net.ssl.trustStore}, the {@code cacerts} of the image) stays as it is.
 */
final class OutboundTrust extends X509ExtendedTrustManager {

    private final X509ExtendedTrustManager standard;
    private final X509ExtendedTrustManager added;

    private OutboundTrust(X509ExtendedTrustManager standard, X509ExtendedTrustManager added) {
        this.standard = standard;
        this.added = added;
    }

    static SSLContext sslContext(Collection<X509Certificate> certificates) {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {trustManager(certificates)}, null);
            return context;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Cannot set up TLS for outgoing connections", e);
        }
    }

    static X509ExtendedTrustManager trustManager(Collection<X509Certificate> certificates)
            throws GeneralSecurityException, IOException {
        X509ExtendedTrustManager standard = trustManager((KeyStore) null);
        return certificates.isEmpty() ? standard : new OutboundTrust(standard, added(certificates));
    }

    static X509ExtendedTrustManager added(Collection<X509Certificate> certificates)
            throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        int number = 0;
        for (X509Certificate certificate : certificates) {
            store.setCertificateEntry("added-" + number++, certificate);
        }
        return trustManager(store);
    }

    /** @param store {@code null} for the trust store of the JVM */
    private static X509ExtendedTrustManager trustManager(KeyStore store) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return Stream.of(factory.getTrustManagers())
                .filter(X509ExtendedTrustManager.class::isInstance)
                .map(X509ExtendedTrustManager.class::cast)
                .findFirst()
                .orElseThrow(() -> new GeneralSecurityException("No X.509 trust manager"));
    }

    @FunctionalInterface
    private interface Check {
        void by(X509ExtendedTrustManager manager) throws CertificateException;
    }

    private void eitherAccepts(Check check) throws CertificateException {
        try {
            check.by(standard);
        } catch (CertificateException refusal) {
            try {
                check.by(added);
            } catch (CertificateException second) {
                // If the added ones know the authority, it is something else that is wrong, for example
                // the name of the host. That says more than that the JVM does not know the authority.
                boolean unknownAuthority = second.getCause() instanceof CertPathBuilderException;
                CertificateException reason = unknownAuthority ? refusal : second;
                reason.addSuppressed(unknownAuthority ? second : refusal);
                throw reason;
            }
        }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
        eitherAccepts(manager -> manager.checkServerTrusted(chain, authType, socket));
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
            throws CertificateException {
        eitherAccepts(manager -> manager.checkServerTrusted(chain, authType, engine));
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        eitherAccepts(manager -> manager.checkServerTrusted(chain, authType));
    }

    // Outgoing connections have no clients to check. The added certificates do not apply.

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
        standard.checkClientTrusted(chain, authType, socket);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
            throws CertificateException {
        standard.checkClientTrusted(chain, authType, engine);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        standard.checkClientTrusted(chain, authType);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return Stream.of(standard, added)
                .flatMap(manager -> Stream.of(manager.getAcceptedIssuers()))
                .toArray(X509Certificate[]::new);
    }
}
