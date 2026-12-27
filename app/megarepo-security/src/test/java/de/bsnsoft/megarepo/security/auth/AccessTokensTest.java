package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions.Answer;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A token is worth what the account it was issued for is worth now. */
class AccessTokensTest {

    private static final String SECRET = "test-secret-key-for-unit-tests-minimum-32-bytes";
    private static final Duration MAX_SESSION = Duration.ofDays(30);

    private final AccessFixture tables = new AccessFixture();
    private final AccessData accessData = tables.accessData();
    private final JwtTokenProvider provider = new JwtTokenProvider(SECRET, Duration.ofHours(12));
    private final DirectorySessions directory = mock(DirectorySessions.class);
    private final AccessTokens tokens = new AccessTokens(provider, accessData, directory, MAX_SESSION);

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
                "alice", Set.of(), stamp("alice"), almostOver, null, Instant.now().plusSeconds(3600));

        String renewed = tokens.issueFor(tokens.authenticate(token).orElseThrow()).orElseThrow();
        assertThat(expiry(renewed)).as("not beyond the end of the session")
                .isBefore(Instant.now().plusSeconds(601));
        assertThat(provider.readAccessToken(renewed).orElseThrow().loggedInAt().getEpochSecond())
                .isEqualTo(almostOver.getEpochSecond());

        String over = provider.generateAccessToken("alice", Set.of(), stamp("alice"),
                Instant.now().minus(MAX_SESSION).minusSeconds(1), null, Instant.now().plusSeconds(3600));
        Authentication caller = tokens.authenticate(over).orElseThrow();
        assertThat(tokens.issueFor(caller)).isEmpty();
        assertThat(tokens.issueFor(callerNamed("alice"))).as("with the password").isPresent();
    }

    private static final UUID SERVER = UUID.randomUUID();

    /** The session of an account from a directory that logged in and was last looked up so long ago. */
    private Authentication sessionOf(String userId, Duration login, DirectoryCheck lastCheck) {
        tables.user(userId, "nx-publisher").setSource("ldap");
        accessData.forget(new AccessChangedEvent());
        Instant now = Instant.now();
        return tokens.authenticate(provider.generateAccessToken(userId, Set.of(), stamp(userId),
                now.minus(login), lastCheck, now.plusSeconds(3600))).orElseThrow();
    }

    private static DirectoryCheck checked(Duration ago) {
        return new DirectoryCheck(
                SERVER, Instant.ofEpochSecond(Instant.now().minus(ago).getEpochSecond()), Set.of("jdoe"));
    }

    @Test
    @DisplayName("an account from a directory is looked up there before its session goes on")
    void directoryConfirms() {
        Authentication caller = sessionOf("jdoe", Duration.ofDays(20), checked(Duration.ofDays(3)));
        when(directory.ask("jdoe", SERVER)).thenAnswer(call -> {
            tables.user("jdoe", "nx-viewer").setSource("ldap");
            return new Answer.Confirmed(checked(Duration.ZERO));
        });

        // The fixture makes a new account of it, with a stamp of its own.
        String renewed = tokens.issueFor(caller).orElseThrow();
        assertThat(provider.readAccessToken(renewed).orElseThrow().directory().at())
                .isAfter(Instant.now().minusSeconds(10));
        assertThat(expiry(renewed)).isAfter(Instant.now().plus(Duration.ofHours(11)));
        assertThat(authorities(renewed)).as("the roles it has now").containsExactly("ROLE_nx-viewer");
    }

    @Test
    @DisplayName("a session ends if the directory does not know the account any more")
    void directoryHasNoSuchAccount() {
        Authentication caller = sessionOf("jdoe", Duration.ofMinutes(5), checked(Duration.ofMinutes(5)));
        when(directory.ask("jdoe", SERVER)).thenReturn(new Answer.Gone(), new Answer.Locked());

        assertThat(tokens.issueFor(caller)).isEmpty();
        assertThat(tokens.issueFor(caller)).as("another account of theirs is locked").isEmpty();
    }

    @Test
    @DisplayName("without an answer a session goes on until 24 hours after the last one")
    void directoryDoesNotAnswer() {
        when(directory.ask(any(), any())).thenReturn(new Answer.Unknown());

        String renewed = tokens.issueFor(sessionOf("jdoe", Duration.ofDays(2), checked(Duration.ofHours(23)))).orElseThrow();
        assertThat(expiry(renewed)).isBetween(Instant.now().plusSeconds(3500), Instant.now().plusSeconds(3601));
        assertThat(provider.readAccessToken(renewed).orElseThrow().directory().at())
                .as("not a new answer").isBefore(Instant.now().minus(Duration.ofHours(22)));

        assertThat(tokens.issueFor(sessionOf("jdoe", Duration.ofDays(2), checked(Duration.ofHours(24))))).isEmpty();
    }

    @Test
    @DisplayName("for a token from before the update the login counts as the last answer")
    void directoryAndAnOldToken() {
        when(directory.ask("jdoe", null)).thenReturn(new Answer.Unknown());

        assertThat(tokens.issueFor(sessionOf("jdoe", Duration.ofHours(23), null))).isPresent();
        assertThat(tokens.issueFor(sessionOf("jdoe", Duration.ofHours(25), null))).isEmpty();
    }

    @Test
    @DisplayName("a session ends when another account of the same person is locked")
    void anotherAccountIsLocked() {
        UserEntity other = tables.user("jane", "nx-viewer");
        other.setSource("ldap");
        tables.user("jdoe", "nx-viewer").setSource("ldap");
        String token = tokenOf("jdoe", new DirectoryCheck(SERVER, Instant.now(), Set.of("jane", "jdoe")));
        assertThat(tokens.authenticate(token)).isPresent();

        for (String status : List.of("LOCKED", "DISABLED")) {
            other.setStatus(status);
            accessData.forget(new AccessChangedEvent());
            assertThat(tokens.authenticate(token)).as(status).isEmpty();
        }
        other.setSource("default");
        accessData.forget(new AccessChangedEvent());
        assertThat(tokens.authenticate(token)).as("a local account by now").isPresent();
    }

    @Test
    @DisplayName("what the directory has said about names counts; without it a similar name is enough")
    void similarNames() {
        for (String name : List.of("muller", "müller")) {
            tables.user(name, "nx-viewer").setSource("ldap");
        }
        String asked = tokenOf("müller", new DirectoryCheck(SERVER, Instant.now(), Set.of("müller")));
        String fromBeforeTheUpdate = tokenOf("müller", null);
        tables.userRepository.findById("muller").orElseThrow().setStatus("LOCKED");
        accessData.forget(new AccessChangedEvent());

        assertThat(tokens.authenticate(asked)).isPresent();
        assertThat(tokens.authenticate(fromBeforeTheUpdate)).isEmpty();
        tables.user("Muller", "nx-viewer");
        assertThat(tokens.authenticate(tokenOf("Muller", null))).as("a local account").isPresent();
    }

    private String tokenOf(String userId, DirectoryCheck check) {
        Instant now = Instant.now();
        return provider.generateAccessToken(userId, Set.of(), stamp(userId), now, check, now.plusSeconds(3600));
    }

    @Test
    @DisplayName("a login does not ask again, and says when the directory was asked")
    void directoryAtTheLogin() {
        tables.user("jdoe", "nx-viewer").setSource("ldap");
        var caller = new UsernamePasswordAuthenticationToken("jdoe", null, List.of());
        DirectoryCheck check = checked(Duration.ofSeconds(40));
        caller.setDetails(check);

        String token = tokens.issueFor(caller).orElseThrow();

        assertThat(provider.readAccessToken(token).orElseThrow().directory()).isEqualTo(check);
        verifyNoInteractions(directory);
        tables.user("alice", "nx-viewer");
        tokens.issueFor(tokens.authenticate(login("alice")).orElseThrow()).orElseThrow();
        verifyNoInteractions(directory);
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
