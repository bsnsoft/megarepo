package de.bsnsoft.megarepo.security.service;

import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.auth.ratelimit.KnownLogins;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.rbac.AccessFixture;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserJpaRepository userJpaRepository;

    private final List<Object> events = new ArrayList<>();
    private final AccessFixture tables = new AccessFixture();

    private PasswordEncoder passwordEncoder;
    private UserService userService;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        userService = new UserService(userJpaRepository, passwordEncoder, events::add,
                new LoginRateLimiter(mock(KnownLogins.class)));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    /**
     * Handing out a role now requires an administrator; see
     * {@link UserServiceRoleAssignmentTest} for that rule and why it exists.
     * This test is about password hashing, so it establishes the caller it needs
     * and stays focused on what it was written to prove.
     */
    private static void authenticateAsAdmin() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "admin", null, List.of(new SimpleGrantedAuthority("ROLE_nx-admin"))));
    }

    @Test
    void createUser_hashesPasswordWithBCrypt() {
        authenticateAsAdmin();
        when(userJpaRepository.existsById("testuser")).thenReturn(false);
        when(userJpaRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        UserEntity created =
                userService.createUser(
                        "testuser", "Test", "User", "test@example.com", "plaintext", "ACTIVE", Set.of("nx-viewer"));

        assertNotNull(created.getPasswordHash());
        assertTrue(passwordEncoder.matches("plaintext", created.getPasswordHash()));
        assertEquals("testuser", created.getUserId());
        assertEquals("Test", created.getFirstName());
        assertEquals("User", created.getLastName());
        assertEquals("test@example.com", created.getEmail());
        assertEquals(Set.of("nx-viewer"), created.getRoles());
        assertEquals(UserStatus.ACTIVE.name(), created.getStatus());
    }

    @Test
    void createUser_throwsIfUserAlreadyExists() {
        when(userJpaRepository.existsById("existing")).thenReturn(true);

        assertThrows(
                IllegalArgumentException.class,
                () -> userService.createUser("existing", "E", "X", "e@x.com", "pass", "ACTIVE", Set.of()));
    }

    /** The other accounts of the same person are locked with it. Unlocking must not bring their sessions back. */
    @Test
    void updateUser_lockingAnLdapAccountEndsTheTokensOfThoseWithTheSameName() {
        for (String name : List.of("jdoe", "JDoe", "other")) {
            tables.user(name).setSource("ldap");
        }
        tables.user(" jdoe");
        Map<String, String> before = stamps();
        lenient().when(tables.userRepository.findAllById(any())).thenAnswer(call -> StreamSupport
                .stream(call.<Iterable<String>>getArgument(0).spliterator(), false)
                .map(name -> tables.userRepository.findById(name).orElseThrow())
                .toList());
        var service = new UserService(tables.userRepository, passwordEncoder, events::add,
                new LoginRateLimiter(mock(KnownLogins.class)));

        service.updateUser("JDoe", "Jane", "Doe", "jane@example.com", "DISABLED", Set.of());

        Map<String, String> after = stamps();
        assertNotEquals(before.get("JDoe"), after.get("JDoe"));
        assertNotEquals(before.get("jdoe"), after.get("jdoe"));
        assertEquals(before.get("other"), after.get("other"));
        assertEquals(before.get(" jdoe"), after.get(" jdoe"), "a local account");
        assertEquals(Map.of("jdoe", List.of("JDoe"), "JDoe", List.of("jdoe")), service.accountsOfTheSameName());
    }

    private Map<String, String> stamps() {
        return tables.userIds().stream().collect(Collectors.toMap(
                name -> name, name -> tables.userRepository.findById(name).orElseThrow().getTokenStamp()));
    }

    @Test
    void changePassword_updatesHashAndTimestamp() {
        UserEntity existing = new UserEntity();
        existing.setUserId("admin");
        existing.setPasswordHash(passwordEncoder.encode("oldpass"));
        existing.setStatus(UserStatus.ACTIVE.name());
        existing.setCreatedAt(Instant.now());
        existing.setUpdatedAt(Instant.now().minusSeconds(3600));

        when(userJpaRepository.findById("admin")).thenReturn(Optional.of(existing));
        when(userJpaRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        userService.changePassword("admin", "newpass");

        ArgumentCaptor<UserEntity> captor = ArgumentCaptor.forClass(UserEntity.class);
        verify(userJpaRepository).save(captor.capture());

        UserEntity saved = captor.getValue();
        assertTrue(passwordEncoder.matches("newpass", saved.getPasswordHash()));
    }

    @Test
    void changePassword_resetsChangePasswordStatus() {
        UserEntity existing = new UserEntity();
        existing.setUserId("newuser");
        existing.setPasswordHash(passwordEncoder.encode("temp"));
        existing.setStatus(UserStatus.CHANGE_PASSWORD.name());
        existing.setCreatedAt(Instant.now());
        existing.setUpdatedAt(Instant.now());

        when(userJpaRepository.findById("newuser")).thenReturn(Optional.of(existing));
        when(userJpaRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        userService.changePassword("newuser", "permanent");

        ArgumentCaptor<UserEntity> captor = ArgumentCaptor.forClass(UserEntity.class);
        verify(userJpaRepository).save(captor.capture());

        assertEquals(UserStatus.ACTIVE.name(), captor.getValue().getStatus());
    }

    /**
     * The value every installation used to start with. It is public, so it must not
     * come back through any of the three ways a password can be set.
     */
    @Test
    void publishedDefaultPassword_isRefusedEverywhere() {
        authenticateAsAdmin();
        UserEntity existing = userWithPassword("admin", "current-password", UserStatus.CHANGE_PASSWORD);
        when(userJpaRepository.findById("admin")).thenReturn(Optional.of(existing));

        for (String published : List.of("admin123", " admin123 ")) {
            assertThrows(IllegalArgumentException.class, () -> userService.changePassword("admin", published));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> userService.changePasswordWithVerification("admin", "current-password", published));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> userService.createUser(
                            "new", "N", "U", "n@example.com", published, "ACTIVE", Set.of("nx-viewer")));
        }

        assertUnchanged(existing, "current-password", UserStatus.CHANGE_PASSWORD);
    }

    /**
     * Otherwise "change your password" could be answered with the same password, and
     * the account would count as secured with nothing changed.
     */
    @Test
    void currentPassword_isRefusedAsNewPassword() {
        UserEntity existing = userWithPassword("admin", "current-password", UserStatus.CHANGE_PASSWORD);
        when(userJpaRepository.findById("admin")).thenReturn(Optional.of(existing));

        assertThrows(
                IllegalArgumentException.class, () -> userService.changePassword("admin", "current-password"));
        assertThrows(
                IllegalArgumentException.class,
                () -> userService.changePasswordWithVerification("admin", "current-password", "current-password"));

        assertUnchanged(existing, "current-password", UserStatus.CHANGE_PASSWORD);
    }

    @Test
    void changePasswordWithVerification_replacesTheShippedPassword() {
        UserEntity existing = userWithPassword("admin", "admin123", UserStatus.CHANGE_PASSWORD);
        when(userJpaRepository.findById("admin")).thenReturn(Optional.of(existing));

        userService.changePasswordWithVerification("admin", "admin123", "a-password-of-my-own");

        assertTrue(passwordEncoder.matches("a-password-of-my-own", existing.getPasswordHash()));
        assertEquals(UserStatus.ACTIVE.name(), existing.getStatus());
        assertEquals(List.of(new PasswordChangedEvent("admin"), new AccessChangedEvent()), events);
    }

    @Test
    void changePassword_announcesTheChange() {
        UserEntity existing = userWithPassword("alice", "current-password", UserStatus.ACTIVE);
        when(userJpaRepository.findById("alice")).thenReturn(Optional.of(existing));

        userService.changePassword("alice", "a-password-of-my-own");

        assertEquals(List.of(new PasswordChangedEvent("alice"), new AccessChangedEvent()), events);
    }

    /**
     * The login reads the stored value with {@code UserStatus.valueOf}. The web UI sent
     * "active", which was stored like that, and the account could not log in any more.
     */
    @ParameterizedTest
    @CsvSource({
        "active, ACTIVE", "ACTIVE, ACTIVE", "Disabled, DISABLED", "locked, LOCKED",
        "changepassword, CHANGE_PASSWORD", "change_password, CHANGE_PASSWORD"
    })
    void status_isStoredInOneForm(String sent, String stored) {
        authenticateAsAdmin();
        UserEntity existing = userWithPassword("alice", "current-password", UserStatus.ACTIVE);
        existing.setRoles(Set.of());
        when(userJpaRepository.findById("alice")).thenReturn(Optional.of(existing));
        when(userJpaRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        assertEquals(stored, userService.updateUser("alice", "A", "L", "a@x.com", sent, Set.of()).getStatus());
        assertEquals(
                stored, userService.createUser("bob", "B", "O", "b@x.com", "secret123", sent, Set.of()).getStatus());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "enabled", "activated"})
    void unknownStatus_isRefused(String status) {
        authenticateAsAdmin();
        UserEntity existing = userWithPassword("alice", "current-password", UserStatus.ACTIVE);
        existing.setRoles(Set.of());
        when(userJpaRepository.findById("alice")).thenReturn(Optional.of(existing));

        assertThrows(
                IllegalArgumentException.class,
                () -> userService.updateUser("alice", "A", "L", "a@x.com", status, Set.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> userService.createUser("bob", "B", "O", "b@x.com", "secret123", status, Set.of()));
        assertUnchanged(existing, "current-password", UserStatus.ACTIVE);
    }

    private UserEntity userWithPassword(String userId, String password, UserStatus status) {
        UserEntity user = new UserEntity();
        user.setUserId(userId);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setStatus(status.name());
        return user;
    }

    private void assertUnchanged(UserEntity user, String password, UserStatus status) {
        verify(userJpaRepository, never()).save(any());
        assertTrue(passwordEncoder.matches(password, user.getPasswordHash()));
        assertEquals(status.name(), user.getStatus());
        assertEquals(List.of(), events);
    }

    @Test
    void findById_returnsUser() {
        UserEntity entity = new UserEntity();
        entity.setUserId("admin");
        when(userJpaRepository.findById("admin")).thenReturn(Optional.of(entity));

        Optional<UserEntity> result = userService.findById("admin");

        assertTrue(result.isPresent());
        assertEquals("admin", result.get().getUserId());
    }

    @Test
    void deleteUser_throwsIfNotFound() {
        when(userJpaRepository.existsById("ghost")).thenReturn(false);

        assertThrows(IllegalArgumentException.class, () -> userService.deleteUser("ghost"));
    }

    @Test
    void deleteUser_deletesExistingUser() {
        when(userJpaRepository.existsById("toDelete")).thenReturn(true);

        userService.deleteUser("toDelete");

        verify(userJpaRepository).deleteById("toDelete");
    }

    @Test
    void verifyPassword_trueForCorrectPassword() {
        UserEntity user = new UserEntity();
        user.setUserId("alice");
        user.setPasswordHash(passwordEncoder.encode("s3cret"));
        when(userJpaRepository.findById("alice")).thenReturn(Optional.of(user));

        assertTrue(userService.verifyPassword("alice", "s3cret"));
    }

    @Test
    void verifyPassword_falseForWrongPassword() {
        UserEntity user = new UserEntity();
        user.setUserId("alice");
        user.setPasswordHash(passwordEncoder.encode("s3cret"));
        when(userJpaRepository.findById("alice")).thenReturn(Optional.of(user));

        org.junit.jupiter.api.Assertions.assertFalse(userService.verifyPassword("alice", "wrong"));
    }

    @Test
    void verifyPassword_falseForLdapUserWithoutHash() {
        UserEntity ldap = new UserEntity();
        ldap.setUserId("bob");
        ldap.setPasswordHash(null);
        when(userJpaRepository.findById("bob")).thenReturn(Optional.of(ldap));

        org.junit.jupiter.api.Assertions.assertFalse(userService.verifyPassword("bob", "anything"));
    }

    @Test
    void verifyPassword_falseForEmptyInput() {
        org.junit.jupiter.api.Assertions.assertFalse(userService.verifyPassword("alice", ""));
    }

    @Test
    void newPassword_endsTheTokensOfTheAccount() {
        UserEntity alice = storedUser("alice");
        String stamp = alice.getTokenStamp();

        userService.changePassword("alice", "another-password");

        assertNotEquals(stamp, alice.getTokenStamp());
        assertTrue(events.contains(new AccessChangedEvent()));
    }

    @Test
    void lockingAnAccount_endsItsTokensForGood() {
        for (String status : List.of("LOCKED", "DISABLED")) {
            UserEntity alice = storedUser("alice");
            String stamp = alice.getTokenStamp();

            userService.updateUser("alice", "A", "B", "a@example.com", status, Set.of());

            // Unlocked again, the account does not get its old tokens back.
            userService.updateUser("alice", "A", "B", "a@example.com", "ACTIVE", Set.of());
            assertNotEquals(stamp, alice.getTokenStamp(), status);
        }
    }

    @Test
    void otherChangesToAnAccount_leaveItsTokensAlone() {
        UserEntity alice = storedUser("alice");
        String stamp = alice.getTokenStamp();

        userService.updateUser("alice", "New", "Name", "a@example.com", "ACTIVE", Set.of());

        assertEquals(stamp, alice.getTokenStamp());
        assertTrue(events.contains(new AccessChangedEvent()), "the roles may have changed");
    }

    private UserEntity storedUser(String userId) {
        var user = new UserEntity();
        user.setUserId(userId);
        user.setPasswordHash(passwordEncoder.encode("current-password"));
        when(userJpaRepository.findById(userId)).thenReturn(Optional.of(user));
        return user;
    }
}
