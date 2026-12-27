package de.bsnsoft.megarepo.security.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
public class JwtTokenProvider {

    private static final String GUEST_TYPE = "guest";
    private static final String STAMP = "stamp";
    private static final String LOGIN_TIME = "auth_time";
    private static final String DIRECTORY = "dir";
    private static final String DIRECTORY_TIME = "dir_time";
    private static final String DIRECTORY_ACCOUNTS = "dir_accounts";

    /**
     * What a token says about an account. Whether that is still true is up to
     * {@link AccessTokens}.
     *
     * @param stamp see {@code UserEntity.getTokenStamp}; {@code null} for an account without one
     * @param loggedInAt when its owner last presented a password
     * @param directory when the directory of the account last said that it exists; {@code null}
     *     for an account of MegaRepo, and in tokens from before 0.12.0
     */
    record AccessToken(String userId, String stamp, Instant loggedInAt, DirectoryCheck directory) {}

    private final SecretKey signingKey;
    private final Duration accessTokenExpiry;

    @Autowired
    public JwtTokenProvider(
            JwtSigningSecret signingSecret,
            @Value("${megarepo.security.jwt.access-token-expiry}") Duration accessTokenExpiry) {
        this(signingSecret.value(), accessTokenExpiry);
    }

    public JwtTokenProvider(String secret, Duration accessTokenExpiry) {
        this.signingKey = Keys.hmacShaKeyFor(padSecret(secret));
        this.accessTokenExpiry = accessTokenExpiry;
    }

    /**
     * A token for an account. The roles in it are for the web UI, which decides by them what to
     * show; the server never reads them back.
     *
     * @param directory see {@link AccessToken}
     * @param validUntil the latest expiry, if that is before the configured lifetime ends
     */
    String generateAccessToken(
            String userId,
            Set<String> roles,
            String stamp,
            Instant loggedInAt,
            DirectoryCheck directory,
            Instant validUntil) {
        Instant now = Instant.now();
        Instant expiry = now.plus(accessTokenExpiry);
        var token = Jwts.builder();
        if (directory != null) {
            token.claim(DIRECTORY, directory.server() == null ? null : directory.server().toString())
                    .claim(DIRECTORY_TIME, directory.at().getEpochSecond())
                    .claim(DIRECTORY_ACCOUNTS, directory.accounts());
        }
        return token.subject(userId)
                .claim("roles", String.join(",", roles))
                .claim("type", "access")
                .claim(STAMP, stamp)
                .claim(LOGIN_TIME, loggedInAt.getEpochSecond())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry.isBefore(validUntil) ? expiry : validUntil))
                .signWith(signingKey)
                .compact();
    }

    /**
     * A token for a Docker client without credentials. The client insists on having
     * one before it pulls; it grants nothing beyond what a request without any token
     * may do, see {@link #isGuestToken}.
     */
    public String generateGuestToken(String guestUserId) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(guestUserId)
                .claim("type", GUEST_TYPE)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(accessTokenExpiry)))
                .signWith(signingKey)
                .compact();
    }

    public boolean validateToken(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Whether a token stands for the guest instead of an account. The name counts as
     * well as the type: earlier versions issued ordinary access tokens to guests.
     */
    public boolean isGuestToken(String token) {
        Claims claims = parseClaims(token);
        return GUEST_TYPE.equals(claims.get("type", String.class))
                || GuestAuthenticationToken.isGuestName(claims.getSubject());
    }

    /** Empty for a token that is not valid, or that belongs to the guest. */
    Optional<AccessToken> readAccessToken(String token) {
        if (!validateToken(token) || isGuestToken(token)) {
            return Optional.empty();
        }
        Claims claims = parseClaims(token);
        if (claims.getSubject() == null) {
            return Optional.empty();
        }
        // Tokens from before 0.12.0 do not say when their owner logged in.
        Long loginTime = claims.get(LOGIN_TIME, Long.class);
        Instant loggedInAt =
                loginTime != null ? Instant.ofEpochSecond(loginTime) : claims.getIssuedAt().toInstant();
        return Optional.of(new AccessToken(
                claims.getSubject(), claims.get(STAMP, String.class), loggedInAt, directoryCheck(claims)));
    }

    private static DirectoryCheck directoryCheck(Claims claims) {
        Long time = claims.get(DIRECTORY_TIME, Long.class);
        if (time == null) {
            return null;
        }
        String server = claims.get(DIRECTORY, String.class);
        List<?> accounts = claims.get(DIRECTORY_ACCOUNTS, List.class);
        return new DirectoryCheck(
                server == null ? null : UUID.fromString(server),
                Instant.ofEpochSecond(time),
                accounts == null
                        ? null
                        : accounts.stream().map(String::valueOf).collect(Collectors.toUnmodifiableSet()));
    }

    private Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private static byte[] padSecret(String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length >= 32) {
            return bytes;
        }
        byte[] padded = new byte[32];
        System.arraycopy(bytes, 0, padded, 0, bytes.length);
        return padded;
    }
}
