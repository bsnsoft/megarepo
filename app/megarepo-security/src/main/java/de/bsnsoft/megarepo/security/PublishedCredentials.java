package de.bsnsoft.megarepo.security;

import org.springframework.security.crypto.password.PasswordEncoder;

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

    /** Initial password of {@code admin} and {@code anonymous} in earlier versions, printed in the README. */
    private static final String DEFAULT_PASSWORD = "admin123";

    /** The hashes V2 and V3 seed. V21 retires them, but not for an existing {@code admin}. */
    private static final Set<String> PASSWORD_HASHES = Set.of(
            "$2a$10$kP5UMwSLkIITjQpBVfVJ4OLbszEagEoO5k1gIpmB7Ox2VmSTSEG3C",
            "$2a$10$PA.MVRspi1fFbheoNZtGOOTeOY9Q2LiaHZKbkWRORPF5wvvpKHhQS");

    private PublishedCredentials() {}

    /** Whether {@code password} is the default password of earlier versions. */
    public static boolean isPassword(String password) {
        return password != null && DEFAULT_PASSWORD.equals(password.strip());
    }

    /** Whether {@code passwordHash} is exactly what a migration seeded, so nobody has changed it since. */
    public static boolean isPasswordHash(String passwordHash) {
        return passwordHash != null && PASSWORD_HASHES.contains(passwordHash);
    }

    /** Whether {@code passwordHash}, however salted, is a hash of the default password. */
    public static boolean isHashOfPassword(String passwordHash, PasswordEncoder encoder) {
        return encoder.matches(DEFAULT_PASSWORD, passwordHash);
    }

    /** Whether {@code secret} is one of the JWT signing keys from the documentation. */
    public static boolean isJwtSecret(String secret) {
        return secret != null && JWT_SECRETS.contains(secret.strip());
    }
}
