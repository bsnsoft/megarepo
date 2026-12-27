package de.bsnsoft.megarepo.core.network;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutboundTrustTest {

    @Test
    @DisplayName("added certificates come on top of the authorities of the JVM")
    void both() throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        X509Certificate[] authorities = ((X509TrustManager) factory.getTrustManagers()[0]).getAcceptedIssuers();
        X509Certificate added = authorities[0];
        X509Certificate other = authorities[1];

        X509TrustManager trust = OutboundTrust.trustManager(List.of(added));

        assertThat(trust.getAcceptedIssuers()).hasSize(authorities.length + 1).contains(authorities);
        assertThatCode(() -> trust.checkServerTrusted(new X509Certificate[] {other}, "UNKNOWN")).doesNotThrowAnyException();
        assertThatThrownBy(() -> OutboundTrust.added(List.of(added))
                        .checkServerTrusted(new X509Certificate[] {other}, "UNKNOWN"))
                .isInstanceOf(CertificateException.class);
    }
}
