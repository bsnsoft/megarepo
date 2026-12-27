package de.bsnsoft.megarepo.security.ssl;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.network.AddressNotAllowedException;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.database.entity.SslCertificateEntity;
import de.bsnsoft.megarepo.database.repository.SslCertificateJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The certificates an administrator has added for servers whose own the JVM does not know:
 * self-signed ones, and those of a certificate authority of the company. They apply to every
 * outgoing connection, as soon as they are saved.
 *
 * <p>Only those count that are marked as trusted and valid at the moment. A certificate that
 * expires is taken out by the next {@link #refresh()}.
 */
@Service
public class SslCertificateService implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(SslCertificateService.class);

    private final SslCertificateJpaRepository sslCertificateRepository;
    private final OutboundNetwork network;

    /** The certificates in use, by fingerprint. {@code null} before the first time. */
    private Map<String, X509Certificate> inUse;

    public SslCertificateService(SslCertificateJpaRepository sslCertificateRepository, OutboundNetwork network) {
        this.sslCertificateRepository = sslCertificateRepository;
        this.network = network;
    }

    @Override
    public void afterSingletonsInstantiated() {
        refresh();
        long unconfirmed = sslCertificateRepository.findAll().stream().filter(entity -> !entity.isTrusted()).count();
        if (unconfirmed > 0) {
            log.warn("{} certificate(s) are stored but not trusted, because they were added when certificates had no "
                    + "effect yet. Trust the ones you need, and delete the others, under Security → SSL Certificates.",
                    unconfirmed);
        }
    }

    /** Applies what is stored, also what another instance has changed or time has. */
    @Scheduled(fixedDelay = 30_000)
    public synchronized void refresh() {
        Instant now = Instant.now();
        Map<String, X509Certificate> valid = new TreeMap<>();
        for (SslCertificateEntity entity : sslCertificateRepository.findAll()) {
            if (!entity.isTrusted()) {
                continue;
            }
            try {
                X509Certificate certificate = parsePem(entity.getPem());
                if (isValidAt(certificate, now)) {
                    valid.put(entity.getFingerprint(), certificate);
                } else if (inUse != null && inUse.containsKey(entity.getFingerprint())) {
                    log.warn("The added certificate '{}' has expired and is no longer trusted", entity.getSubjectCn());
                }
            } catch (IllegalArgumentException e) {
                log.error("Ignoring the stored certificate '{}': {}", entity.getSubjectCn(), e.getMessage());
            }
        }
        if (inUse == null || !inUse.keySet().equals(valid.keySet())) {
            inUse = valid;
            network.trust(valid.values());
            log.info("Outgoing connections trust {} added certificate(s)", valid.size());
        }
    }

    private synchronized boolean isInUse(String fingerprint) {
        return inUse != null && inUse.containsKey(fingerprint);
    }

    private static boolean isValidAt(X509Certificate certificate, Instant time) {
        return !time.isBefore(certificate.getNotBefore().toInstant())
                && !time.isAfter(certificate.getNotAfter().toInstant());
    }

    public List<SslCertificateEntity> listCertificates() {
        return sslCertificateRepository.findAll();
    }

    /**
     * Adds a certificate and trusts it. Adding one that is stored but not trusted trusts it.
     *
     * <p>Not one transaction with {@link #refresh()}: what connections rely on has to be what
     * is really stored.
     */
    public SslCertificateEntity addCertificateFromPem(String pem) {
        X509Certificate x509 = parsePem(pem);
        String fingerprint = computeFingerprint(x509);

        var existing = sslCertificateRepository.findByFingerprint(fingerprint);
        if (existing.isPresent()) {
            if (!existing.get().isTrusted()) {
                return setTrusted(existing.get().getId(), true);
            }
            throw new IllegalArgumentException("Certificate with fingerprint " + fingerprint + " already exists");
        }

        SslCertificateEntity entity = new SslCertificateEntity();
        entity.setPem(pem.strip());
        entity.setSubjectCn(extractCn(x509.getSubjectX500Principal().getName()));
        entity.setIssuerCn(extractCn(x509.getIssuerX500Principal().getName()));
        entity.setIssuerOrg(extractField(x509.getIssuerX500Principal().getName(), "O"));
        entity.setFingerprint(fingerprint);
        entity.setIssuedOn(x509.getNotBefore().toInstant());
        entity.setExpiresOn(x509.getNotAfter().toInstant());
        entity.setCreatedAt(Instant.now());

        SslCertificateEntity saved = sslCertificateRepository.save(entity);
        refresh();
        return saved;
    }

    /** Decides whether connections rely on a stored certificate. */
    public SslCertificateEntity setTrusted(UUID id, boolean trusted) {
        SslCertificateEntity entity = sslCertificateRepository
                .findById(id)
                .orElseThrow(() -> new NotFoundException("SSL certificate not found: " + id));
        entity.setTrusted(trusted);
        SslCertificateEntity saved = sslCertificateRepository.save(entity);
        refresh();
        return saved;
    }

    /**
     * Connect to a remote host via SSL and return the server certificate chain as parsed entities.
     * Does NOT persist them -- caller can inspect and then call addCertificateFromPem to save.
     */
    public List<SslCertificateEntity> fetchCertificatesFromHost(String hostname, int port) {
        try {
            X509Certificate[] chain = new CertificateFetcher(network).fetch(hostname, port);
            List<SslCertificateEntity> result = new ArrayList<>();
            for (X509Certificate cert : chain) {
                String pem = toPem(cert);
                String fingerprint = computeFingerprint(cert);

                SslCertificateEntity entity = new SslCertificateEntity();
                entity.setPem(pem);
                entity.setSubjectCn(extractCn(cert.getSubjectX500Principal().getName()));
                entity.setIssuerCn(extractCn(cert.getIssuerX500Principal().getName()));
                entity.setIssuerOrg(extractField(cert.getIssuerX500Principal().getName(), "O"));
                entity.setFingerprint(fingerprint);
                entity.setIssuedOn(cert.getNotBefore().toInstant());
                entity.setExpiresOn(cert.getNotAfter().toInstant());
                entity.setTrusted(isInUse(fingerprint));
                result.add(entity);
            }
            return result;
        } catch (AddressNotAllowedException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to fetch certificates from " + hostname + ":" + port + ": " + e.getMessage(), e);
        }
    }

    public void deleteCertificate(UUID id) {
        if (!sslCertificateRepository.existsById(id)) {
            throw new NotFoundException("SSL certificate not found: " + id);
        }
        sslCertificateRepository.deleteById(id);
        refresh();
    }

    // ── Internal helpers ─────────────────────────────────────────────────

    X509Certificate parsePem(String pem) {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            byte[] bytes = pem.strip().getBytes(StandardCharsets.UTF_8);
            return (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid PEM certificate: " + e.getMessage(), e);
        }
    }

    String computeFingerprint(X509Certificate cert) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha256.digest(cert.getEncoded());
            return formatFingerprint(digest);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute certificate fingerprint", e);
        }
    }

    private String formatFingerprint(byte[] digest) {
        String hex = HexFormat.of().withUpperCase().formatHex(digest);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hex.length(); i += 2) {
            if (!sb.isEmpty()) {
                sb.append(':');
            }
            sb.append(hex, i, i + 2);
        }
        return sb.toString();
    }

    String extractCn(String dn) {
        return extractField(dn, "CN");
    }

    String extractField(String dn, String field) {
        if (dn == null) {
            return null;
        }
        // Parse DN fields - handle escaped commas and quoted values
        String prefix = field + "=";
        int start = dn.indexOf(prefix);
        if (start < 0) {
            return null;
        }
        start += prefix.length();
        int end = dn.indexOf(',', start);
        if (end < 0) {
            end = dn.length();
        }
        return dn.substring(start, end).strip();
    }

    private String toPem(X509Certificate cert) {
        try {
            byte[] encoded = cert.getEncoded();
            String base64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(encoded);
            return "-----BEGIN CERTIFICATE-----\n" + base64 + "\n-----END CERTIFICATE-----";
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encode certificate to PEM", e);
        }
    }
}
