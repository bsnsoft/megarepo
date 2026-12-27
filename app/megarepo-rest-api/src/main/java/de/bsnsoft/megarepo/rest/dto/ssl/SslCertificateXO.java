package de.bsnsoft.megarepo.rest.dto.ssl;

import java.time.Instant;
import java.util.UUID;

/**
 * @param trusted whether outgoing connections rely on it. Certificates stored before version
 *                0.12.0, when they had no effect, have to be confirmed first
 * @param expired whether it is past its date. Then it is not relied on, whatever {@code trusted} says
 */
public record SslCertificateXO(
        UUID id,
        String pem,
        String subjectCn,
        String issuerCn,
        String issuerOrg,
        String fingerprint,
        Instant issuedOn,
        Instant expiresOn,
        Instant createdAt,
        boolean trusted,
        boolean expired) {}
