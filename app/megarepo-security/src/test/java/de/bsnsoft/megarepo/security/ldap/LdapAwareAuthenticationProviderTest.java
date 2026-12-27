package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.auth.DirectoryCheck;
import de.bsnsoft.megarepo.security.auth.VerifiedPasswords;
import de.bsnsoft.megarepo.security.auth.ratelimit.KnownLogins;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.auth.ratelimit.TooManyLoginAttemptsException;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Names;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.AccessFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

import javax.naming.NamingException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LdapAwareAuthenticationProviderTest {

    private static final String LOCAL_PASSWORD = "local-secret";
    private static final String DIRECTORY_PASSWORD = "directory-secret";

    private static final UUID SERVER = UUID.randomUUID();

    private final PasswordEncoder passwordEncoder = spy(new BCryptPasswordEncoder(4));

    private final AccessFixture tables = new AccessFixture();
    private final UserJpaRepository users = tables.userRepository;
    @Mock private LdapAuthenticationService directory;
    @Mock private JdbcTemplate database;

    private LdapAwareAuthenticationProvider provider;

    @BeforeEach
    void setUp() {
        AccessData accessData = tables.accessData();
        provider = new LdapAwareAuthenticationProvider(
                users, passwordEncoder, directory,
                new DirectoryAccounts(directory, accessData, users,
                        new DirectoryRoles(users, database, event -> accessData.forget((AccessChangedEvent) event)), passwordEncoder,
                        TransactionOperations.withoutTransaction()),
                new LoginRateLimiter(mock(KnownLogins.class)),
                new VerifiedPasswords(accessData, Duration.ofSeconds(60)));
        lenient().when(directory.authenticate(any(), any())).thenReturn(Optional.empty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "CHANGE_PASSWORD", "DISABLED"})
    void aDirectoryEntryNeverSignsInAsTheLocalAccountOfTheSameName(String status) {
        UserEntity admin = account("admin", "default", status, "nx-admin");
        directoryKnows("admin", Set.of());

        assertThatThrownBy(() -> authenticate("admin", DIRECTORY_PASSWORD))
                .isInstanceOf(BadCredentialsException.class);

        verifyNoInteractions(directory);
        verify(users, never()).save(any());
        assertThat(admin.getSource()).isEqualTo("default");
        assertThat(admin.getStatus()).isEqualTo(status);
    }

    /** A login used to set the status back to ACTIVE, so disabling such an account did nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"LOCKED", "DISABLED"})
    void aDirectoryAccountStaysLockedOut(String status) {
        UserEntity alice = account("alice", "ldap", status, "nx-viewer");
        directoryKnows("alice", Set.of());

        assertThatThrownBy(() -> authenticate("alice", DIRECTORY_PASSWORD))
                .isInstanceOf(BadCredentialsException.class);
        assertThat(alice.getStatus()).isEqualTo(status);
    }

    @Test
    void aLocalAccountSignsInWithItsLocalPassword() {
        account("admin", "default", "ACTIVE", "nx-admin");

        assertThat(authorities(authenticate("admin", LOCAL_PASSWORD))).containsExactly("ROLE_nx-admin");
        verifyNoInteractions(directory);
    }

    @Test
    void anExistingLdapAccountStillSignsInThroughTheDirectory() {
        UserEntity jdoe = account("jdoe", "ldap", "ACTIVE", "nx-developer");
        directoryKnows("jdoe", Set.of());

        assertThat(authorities(authenticate("jdoe", DIRECTORY_PASSWORD))).containsExactly("ROLE_nx-developer");
        assertThat(jdoe.getSource()).isEqualTo("ldap");
        assertThat(jdoe.getEmail()).isEqualTo("jdoe@example.com");
    }

    @Test
    void anLdapAccountDoesNotSignInWithALocalPassword() {
        account("jdoe", "ldap", "ACTIVE", "nx-developer");

        assertThatThrownBy(() -> authenticate("jdoe", LOCAL_PASSWORD)).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void anOutageOfTheDatabaseIsNotAWrongPassword() {
        account("admin", "default", "ACTIVE", "nx-admin");
        when(users.findById("admin")).thenThrow(new IllegalStateException("no connection"));
        for (int i = 0; i < 20; i++) {
            String password = "guess " + i;
            assertThatThrownBy(() -> authenticate("admin", password)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void afterTenWrongPasswordsTheNextIsNotChecked() {
        account("admin", "default", "ACTIVE", "nx-admin");
        for (int i = 0; i < 10; i++) {
            String password = "guess " + i;
            assertThatThrownBy(() -> authenticate("admin", password)).isInstanceOf(BadCredentialsException.class);
        }

        assertThatThrownBy(() -> authenticate("admin", LOCAL_PASSWORD)).isInstanceOf(TooManyLoginAttemptsException.class);
    }

    /** Whoever may not guess any more must not find out here either that a guess was right. */
    @Test
    void theBrakeCountsForAPasswordThatIsRememberedAsWell() {
        account("admin", "default", "ACTIVE", "nx-admin");
        authenticate("admin", LOCAL_PASSWORD);
        for (int i = 0; i < 10; i++) {
            String password = "guess " + i;
            assertThatThrownBy(() -> authenticate("admin", password)).isInstanceOf(BadCredentialsException.class);
        }

        assertThatThrownBy(() -> authenticate("admin", LOCAL_PASSWORD)).isInstanceOf(TooManyLoginAttemptsException.class);
    }

    @Test
    void aRightPasswordIsCheckedOnce() {
        account("ci", "default", "ACTIVE", "nx-publisher");
        directoryKnows("jdoe", Set.of());

        for (int i = 0; i < 50; i++) {
            Authentication ci = authenticate("ci", LOCAL_PASSWORD);
            assertThat(authorities(ci)).containsExactly("ROLE_nx-publisher");
            assertThat(ci.getDetails()).isNull();
        }
        verify(passwordEncoder, times(1)).matches(any(), any());

        account("jdoe", "ldap", "ACTIVE", "nx-viewer");
        for (int i = 0; i < 50; i++) {
            assertThat(authenticate("jdoe", DIRECTORY_PASSWORD).getDetails())
                    .isInstanceOfSatisfying(DirectoryCheck.class, check -> assertThat(check.server()).isEqualTo(SERVER));
        }
        verify(directory, times(1)).authenticate("jdoe", DIRECTORY_PASSWORD);
    }

    /** A build that logs in as "Max.Muster" must not cost a question to the directory for every file. */
    @Test
    void anotherSpellingOfTheNameIsRememberedAsWell() {
        account("max.muster", "ldap", "ACTIVE", "nx-viewer");
        for (String name : List.of("max.muster", "Max.Muster")) {
            directoryKnows(name, "max.muster", Set.of());
        }

        for (int i = 0; i < 20; i++) {
            for (String name : List.of("max.muster", "Max.Muster")) {
                assertThat(authenticate(name, DIRECTORY_PASSWORD).getName()).isEqualTo("max.muster");
            }
        }

        for (String name : List.of("max.muster", "Max.Muster")) {
            verify(directory, times(1)).authenticate(name, DIRECTORY_PASSWORD);
        }
    }

    @Test
    void aNameUnknownHereIsCreatedFromTheDirectory() {
        directoryKnows("newcomer", Set.of());

        assertThat(authorities(authenticate("newcomer", DIRECTORY_PASSWORD))).containsExactly("ROLE_nx-viewer");
        verify(users).save(any());
    }

    @Test
    void anAccountCreatedLocallyDuringTheDirectoryLookupIsNotTakenOver() {
        lenient().when(directory.authenticate("late", DIRECTORY_PASSWORD)).thenAnswer(call -> {
            account("late", "default", "ACTIVE", "nx-admin");
            return Optional.of(entry("late", Set.of()));
        });

        assertThatThrownBy(() -> authenticate("late", DIRECTORY_PASSWORD)).isInstanceOf(BadCredentialsException.class);
        verify(users, never()).save(any());
    }

    private Authentication authenticate(String user, String password) {
        return provider.authenticate(new UsernamePasswordAuthenticationToken(user, password));
    }

    private void directoryKnows(String user, Set<String> groups) {
        directoryKnows(user, user, groups);
    }

    private void directoryKnows(String typed, String user, Set<String> groups) {
        lenient().when(directory.authenticate(typed, DIRECTORY_PASSWORD)).thenReturn(Optional.of(entry(user, groups)));
        try {
            lenient().when(directory.namesOf(entry(user, groups), Set.of(user)))
                    .thenReturn(new Names(Set.of(user), Set.of()));
        } catch (NamingException e) {
            throw new AssertionError(e);
        }
    }

    private static LdapUserInfo entry(String user, Set<String> groups) {
        return new LdapUserInfo(
                "uid=" + user + ",dc=example", List.of(user), "Jane Doe", user + "@example.com", groups, SERVER);
    }

    private UserEntity account(String userId, String source, String status, String role) {
        UserEntity entity = tables.user(userId);
        entity.setSource(source);
        entity.setStatus(status);
        entity.setPasswordHash(passwordEncoder.encode(LOCAL_PASSWORD));
        entity.setRoles(new HashSet<>(Set.of(role)));
        return entity;
    }

    private static List<String> authorities(Authentication authentication) {
        return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
    }
}
