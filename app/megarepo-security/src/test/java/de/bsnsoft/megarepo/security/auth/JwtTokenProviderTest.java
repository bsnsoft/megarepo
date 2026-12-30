package de.bsnsoft.megarepo.security.auth;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtTokenProviderTest {

    private JwtTokenProvider jwtTokenProvider;

    @BeforeEach
    void setUp() {
        jwtTokenProvider = new JwtTokenProvider(
                "test-secret-key-for-unit-tests-minimum-32-bytes", Duration.ofMinutes(30));
    }

    @Test
    void generateAccessToken_createsValidToken() {
        String token = accessToken(jwtTokenProvider, "admin", Set.of("nx-admin"));

        assertNotNull(token);
        assertTrue(jwtTokenProvider.validateToken(token));
    }

    @Test
    void readAccessToken_returnsWhatWasIssued() {
        Instant login = Instant.ofEpochSecond(1_800_000_000);
        var check = new DirectoryCheck(UUID.randomUUID(), Instant.ofEpochSecond(1_800_000_600),
                Set.of("jdoe", "Jane, Doe"));
        String token = jwtTokenProvider.generateAccessToken(
                "testuser", Set.of("nx-viewer"), "stamp", login, check, Instant.now().plusSeconds(60));

        assertEquals(
                Optional.of(new JwtTokenProvider.AccessToken("testuser", "stamp", login, check)),
                jwtTokenProvider.readAccessToken(token));
    }

    /** "Not asked" must not become "has no other account". */
    @Test
    void readAccessToken_knowsWhetherTheDirectoryWasAskedForOtherAccounts() {
        var check = new DirectoryCheck(null, Instant.ofEpochSecond(1_800_000_600), null);
        String token = jwtTokenProvider.generateAccessToken(
                "testuser", Set.of(), "stamp", Instant.now(), check, Instant.now().plusSeconds(60));

        assertEquals(check, jwtTokenProvider.readAccessToken(token).orElseThrow().directory());
    }

    @Test
    void readAccessToken_isEmptyForGuests() {
        assertEquals(Optional.empty(), jwtTokenProvider.readAccessToken(jwtTokenProvider.generateGuestToken("ci")));
    }

    /** The web UI decides by them what to show, see jwt.ts. */
    @Test
    void generateAccessToken_carriesTheRolesForTheWebUi() {
        String token = accessToken(jwtTokenProvider, "admin", Set.of("nx-admin"));
        String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8);

        assertTrue(payload.contains("\"roles\":\"nx-admin\""), payload);
    }

    @Test
    void validateToken_returnsFalseForInvalidToken() {
        assertFalse(jwtTokenProvider.validateToken("invalid.token.here"));
    }

    @Test
    void validateToken_returnsFalseForNullToken() {
        assertFalse(jwtTokenProvider.validateToken(null));
    }

    /**
     * CVE-2026-142242: jjwt unpacks a compressed payload whatever its size. MegaRepo has only a key to
     * check signatures with. An encrypted token is refused because there is no key to decrypt it, and a
     * signed one is unpacked after its signature was found to be right.
     */
    @Test
    void validateToken_doesNotUnpackATokenOfSomebodyElse() throws Exception {
        var rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPublic();
        var bomb = Jwts.builder().subject("0".repeat(50_000_000)).compressWith(Jwts.ZIP.DEF);
        var tokens = List.of(
                bomb.encryptWith(rsa, Jwts.KEY.RSA_OAEP_256, Jwts.ENC.A128GCM).compact(),
                Jwts.builder().subject("0".repeat(50_000_000)).compressWith(Jwts.ZIP.DEF)
                        .signWith(Jwts.SIG.HS256.key().build()).compact());
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        jwtTokenProvider.validateToken("load.the.classes");

        for (String token : tokens) {
            assertTrue(token.length() < 1_000_000);
            long before = threads.getThreadAllocatedBytes(Thread.currentThread().threadId());
            assertFalse(jwtTokenProvider.validateToken(token));
            long allocated = threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before;
            assertTrue(allocated < 10_000_000, allocated + " bytes");
        }
    }

    @Test
    void validateToken_returnsFalseForExpiredToken() {
        JwtTokenProvider shortLived = new JwtTokenProvider(
                "test-secret-key-for-unit-tests-minimum-32-bytes", Duration.ofMillis(-1));

        String token = accessToken(shortLived, "admin", Set.of("nx-admin"));

        assertFalse(jwtTokenProvider.validateToken(token));
    }

    @Test
    void generateAccessToken_withShortSecret_padsToMinimumLength() {
        JwtTokenProvider shortSecret = new JwtTokenProvider("short", Duration.ofMinutes(30));

        String token = accessToken(shortSecret, "admin", Set.of("nx-admin"));

        assertNotNull(token);
        assertTrue(shortSecret.validateToken(token));
    }

    private static String accessToken(JwtTokenProvider provider, String userId, Set<String> roles) {
        Instant now = Instant.now();
        return provider.generateAccessToken(userId, roles, "stamp", now, null, now.plusSeconds(3600));
    }
}
