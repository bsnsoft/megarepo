package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import de.bsnsoft.megarepo.security.PublishedCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * The secret access tokens are signed with.
 *
 * <p>{@code megarepo.security.jwt.secret} wins when an operator has set it.
 * Otherwise — not set, or set to one of the placeholders from our own
 * documentation, which anyone could sign an administrator token with — a random
 * secret is generated once and kept in the database. Starting anyway instead of
 * refusing is deliberate: installations that pull {@code latest} with an old
 * Compose file have to come back up after the update. The cost is one new login.
 *
 * <p>The database is the storage because all instances of an installation share it,
 * unlike the data directory. See {@code V20__instance_secrets.sql}.
 */
@Component
public class JwtSigningSecret {

    private static final Logger log = LoggerFactory.getLogger(JwtSigningSecret.class);

    static final String SECRET_NAME = "jwt-signing-secret";

    /** Below this HMAC-SHA256 has less key material than it produces hash. */
    static final int RECOMMENDED_BYTES = 32;

    private static final int GENERATED_BYTES = 48;

    private final String value;

    public JwtSigningSecret(
            @Value("${megarepo.security.jwt.secret:}") String configured, InstanceSecretJpaRepository secrets) {
        this.value = resolve(configured, secrets);
    }

    public String value() {
        return value;
    }

    private static String resolve(String configured, InstanceSecretJpaRepository secrets) {
        if (configured == null || configured.isBlank()) {
            return storedSecret(secrets);
        }
        if (PublishedCredentials.isJwtSecret(configured)) {
            log.warn("megarepo.security.jwt.secret is set to a placeholder from the MegaRepo documentation, which "
                    + "anyone can use to forge a login. It is ignored; a generated secret is used instead. "
                    + "Remove the setting, or set your own random value.");
            return storedSecret(secrets);
        }
        if (configured.getBytes(StandardCharsets.UTF_8).length < RECOMMENDED_BYTES) {
            log.warn("megarepo.security.jwt.secret is shorter than {} bytes and therefore easier to guess. It still "
                    + "works, but replace it with a longer random value (openssl rand -base64 48), or remove it to "
                    + "use a generated one. Either way everyone has to log in again once.", RECOMMENDED_BYTES);
        }
        return configured;
    }

    private static String storedSecret(InstanceSecretJpaRepository secrets) {
        if (secrets.insertIfAbsent(SECRET_NAME, generate()) > 0) {
            log.info("Generated a random JWT signing secret and stored it in the database");
        }
        // Read back rather than keep the generated value: another instance may
        // have been faster, and then its secret is the one that counts.
        return secrets.findById(SECRET_NAME)
                .orElseThrow(() -> new IllegalStateException("The JWT signing secret could not be stored"))
                .getValue();
    }

    private static String generate() {
        byte[] bytes = new byte[GENERATED_BYTES];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
