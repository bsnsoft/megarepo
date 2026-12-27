package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.AccessFixture;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** A token is worth what the account it was issued for is worth now. */
class AccessTokensTest {

    private static final String SECRET = "test-secret-key-for-unit-tests-minimum-32-bytes";
    private static final Duration MAX_SESSION = Duration.ofDays(30);

    private final AccessFixture tables = new AccessFixture();
    private final AccessData accessData = tables.accessData();
    private final JwtTokenProvider provider = new JwtTokenProvider(SECRET, Duration.ofHours(12));
    private final AccessTokens tokens = new AccessTokens(provider, accessData, MAX_SESSION);

    @Test
    @DisplayName("the roles are those the account has now, not those from the login")
    void rolesAreReadFromTheAccount() {
        tables.user("alice", "nx-admin");
        String token = login("alice");
        assertThat(authorities(token)).containsExactly("ROLE_nx-admin");

        tables.user("alice", "nx-viewer").invalidateTokens();
        accessData.forget(new AccessChangedEvent());
        assertThat(tokens.authenticate(token)).as("another account of the same name").isEmpty();

        UserEntity bob = tables.user("bob", "nx-admin");
        String running = login("bob");
        bob.setRoles(Set.of("nx-viewer"));
        accessData.forget(new AccessChangedEvent());
        assertThat(authorities(running)).containsExactly("ROLE_nx-viewer");
    }

    @Test
    @DisplayName("a token does not outlive its account")
    void lockedDisabledDeleted() {
        for (String status : List.of("LOCKED", "DISABLED")) {
            UserEntity user = tables.user("alice", "nx-viewer");
            accessData.forget(new AccessChangedEvent());
            String token = login("alice");
            user.setStatus(status);
            assertThat(tokens.authenticate(token)).as("before anybody has noticed").isPresent();
            tables.pass(Duration.ofSeconds(31));
            assertThat(tokens.authenticate(token)).as(status).isEmpty();
            assertThat(tokens.issueFor(callerNamed("alice"))).as("renewing as %s", status).isEmpty();
        }

        tables.user("alice", "nx-viewer");
        accessData.forget(new AccessChangedEvent());
        String token = login("alice");
        tables.deleteUser("alice");
        tables.pass(Duration.ofSeconds(31));
        assertThat(tokens.authenticate(token)).isEmpty();

        tables.user("alice", "nx-admin");
        accessData.forget(new AccessChangedEvent());
        assertThat(tokens.authenticate(token)).as("a new account of the same name").isEmpty();
    }

    @Test
    @DisplayName("tokens end when they are invalidated, and new ones work")
    void invalidated() {
        UserEntity alice = tables.user("alice", "nx-viewer");
        String old = login("alice");

        alice.invalidateTokens();
        accessData.forget(new AccessChangedEvent());

        assertThat(tokens.authenticate(old)).isEmpty();
        assertThat(tokens.authenticate(login("alice"))).isPresent();
    }

    @Test
    @DisplayName("renewing goes on for as long as the session may last, not for ever")
    void sessionEnds() {
        tables.user("alice", "nx-viewer");
        Instant almostOver = Instant.now().minus(MAX_SESSION).plusSeconds(600);
        String token = provider.generateAccessToken(
                "alice", Set.of(), stamp("alice"), almostOver, Instant.now().plusSeconds(3600));

        String renewed = tokens.issueFor(tokens.authenticate(token).orElseThrow()).orElseThrow();
        assertThat(expiry(renewed)).as("not beyond the end of the session")
                .isBefore(Instant.now().plusSeconds(601));
        assertThat(provider.readAccessToken(renewed).orElseThrow().loggedInAt().getEpochSecond())
                .isEqualTo(almostOver.getEpochSecond());

        String over = provider.generateAccessToken("alice", Set.of(), stamp("alice"),
                Instant.now().minus(MAX_SESSION).minusSeconds(1), Instant.now().plusSeconds(3600));
        Authentication caller = tokens.authenticate(over).orElseThrow();
        assertThat(tokens.issueFor(caller)).isEmpty();
        assertThat(tokens.issueFor(callerNamed("alice"))).as("with the password").isPresent();
    }

    /** What versions before 0.12.0 issued, for an account that existed before the update. */
    @Test
    @DisplayName("a token from before the update keeps working, and can be renewed")
    void tokenOfAnEarlierVersion() throws Exception {
        UserEntity alice = tables.user("alice", "nx-viewer");
        var stamp = UserEntity.class.getDeclaredField("tokenStamp");
        stamp.setAccessible(true);
        stamp.set(alice, null);
        Instant issued = Instant.now().minusSeconds(60);
        String token = Jwts.builder()
                .subject("alice")
                .claim("roles", "nx-admin")
                .claim("type", "access")
                .issuedAt(Date.from(issued))
                .expiration(Date.from(issued.plus(Duration.ofHours(12))))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThat(authorities(token)).containsExactly("ROLE_nx-viewer");
        assertThat(tokens.authenticate(tokens.issueFor(tokens.authenticate(token).orElseThrow()).orElseThrow()))
                .isPresent();

        alice.invalidateTokens();
        accessData.forget(new AccessChangedEvent());
        assertThat(tokens.authenticate(token)).isEmpty();
    }

    @Test
    @DisplayName("guest tokens and garbage stand for nobody")
    void nobody() {
        tables.user("anonymous", "nx-anonymous");

        assertThat(tokens.authenticate(provider.generateGuestToken("anonymous"))).isEmpty();
        assertThat(tokens.authenticate(login("anonymous"))).isEmpty();
        assertThat(tokens.authenticate("garbage")).isEmpty();
    }

    private String login(String userId) {
        return tokens.issueFor(callerNamed(userId)).orElseThrow();
    }

    private static Authentication callerNamed(String userId) {
        return new UsernamePasswordAuthenticationToken(userId, null, List.of());
    }

    private String stamp(String userId) {
        return accessData.account(userId).orElseThrow().tokenStamp();
    }

    private List<String> authorities(String token) {
        return tokens.authenticate(token).orElseThrow().getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();
    }

    private static Instant expiry(String token) {
        return Optional.of(token)
                .map(value -> Jwts.parser()
                        .verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                        .build()
                        .parseSignedClaims(value)
                        .getPayload()
                        .getExpiration()
                        .toInstant())
                .orElseThrow();
    }
}
