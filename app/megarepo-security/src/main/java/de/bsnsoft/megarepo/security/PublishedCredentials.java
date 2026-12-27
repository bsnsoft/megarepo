package de.bsnsoft.megarepo.security;

import java.util.Set;

/**
 * Credentials that are printed in this project's public source and documentation.
 *
 * <p>Earlier versions shipped them as defaults or as copy-and-paste examples, so
 * they are still out there in Compose files and databases. Everybody can read
 * them, which makes each of them equivalent to no credential at all. This class is
 * the one list of them; the values stay here so that they can be recognised and
 * refused.
 */
public final class PublishedCredentials {

    private static final Set<String> JWT_SECRETS = Set.of(
            // application.yml, app/docker-compose.yml and docs/admin-guide.md
            "change-me-in-production",
            // DOCKER_README.md
            "changeme-jwt-secret",
            // .env.example
            "CHANGE-ME-generate-with-openssl-rand-base64-48",
            // README.md
            "your-secret-here",
            "your-secure-random-secret");

    private PublishedCredentials() {}

    /** Whether {@code secret} is one of the JWT signing keys from the documentation. */
    public static boolean isJwtSecret(String secret) {
        return secret != null && JWT_SECRETS.contains(secret.strip());
    }
}
