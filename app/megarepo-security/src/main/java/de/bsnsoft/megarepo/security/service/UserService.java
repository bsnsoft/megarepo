package de.bsnsoft.megarepo.security.service;

import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository.AccountName;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository.DirectoryRole;
import de.bsnsoft.megarepo.security.PublishedCredentials;
import de.bsnsoft.megarepo.security.auth.AccountNames;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class UserService {

    /**
     * The authority a caller must hold to hand out roles, in the
     * {@code ROLE_}-prefixed form that reaches the security context. Kept as a
     * literal rather than referencing {@code SecurityConfig} so that this check
     * does not depend on the class whose omissions it exists to survive.
     */
    private static final String ADMIN_AUTHORITY = "ROLE_nx-admin";

    private final UserJpaRepository userJpaRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher eventPublisher;
    private final LoginRateLimiter rateLimiter;

    public UserService(
            UserJpaRepository userJpaRepository,
            PasswordEncoder passwordEncoder,
            ApplicationEventPublisher eventPublisher,
            LoginRateLimiter rateLimiter) {
        this.userJpaRepository = userJpaRepository;
        this.passwordEncoder = passwordEncoder;
        this.eventPublisher = eventPublisher;
        this.rateLimiter = rateLimiter;
    }

    /**
     * Second line of defense against privilege escalation: only an administrator
     * may grant or revoke roles.
     *
     * <p>The filter chain in {@code SecurityConfig} already keeps non-admins off
     * the user-administration endpoints, and that is where authorization in this
     * project belongs. This check exists because that arrangement is one
     * oversight away from failing: authorization lives in a path-pattern list,
     * so a controller mapped under a prefix nobody thought to name inherits
     * {@code /api/v1/** -> authenticated()} and is wide open, silently and with
     * no compile error. That is precisely how the user API came to be reachable
     * by every logged-in account. Role assignment is the escalation primitive —
     * whoever can set {@code roles} can become an administrator and then do
     * everything else — so it is worth guarding where the change actually
     * happens, independently of how the request was routed.
     *
     * <p>Deliberately fails closed when there is no authenticated caller. No
     * bootstrap or migration path calls this service today — the initial
     * {@code admin} account is seeded in SQL by
     * {@code V2__seed_default_data.sql}, {@code AdminPasswordSetup} sets its
     * password on the entity directly, and so do LDAP logins with their roles —
     * so refusing an unauthenticated role grant costs nothing and keeps a future
     * internal caller from quietly becoming a way around this.
     *
     * <p>Scoped to role changes on purpose. It is not a second copy of the
     * "must be admin to touch users" rule; duplicating that here would drift
     * from the chain and give a false sense that the chain is optional. Renaming
     * a user without touching roles grants nothing and stays the chain's call.
     */
    private static void requireAdminToChangeRoles(Set<String> currentRoles, Set<String> requestedRoles) {
        Set<String> effectiveRequested = requestedRoles == null ? Set.of() : requestedRoles;
        if (effectiveRequested.equals(currentRoles)) {
            return;
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean isAdmin = authentication != null
                && authentication.isAuthenticated()
                && authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(ADMIN_AUTHORITY::equals);

        if (!isAdmin) {
            throw new AccessDeniedException("Only an administrator may assign roles");
        }
    }

    @Transactional
    public UserEntity createUser(
            String userId,
            String firstName,
            String lastName,
            String email,
            String password,
            String status,
            Set<String> roles) {
        // Checked before the existence probe so that a caller who may not grant
        // roles cannot use the differing error responses to enumerate accounts.
        requireAdminToChangeRoles(Set.of(), roles);

        UserStatus newStatus = UserStatus.parse(status);
        if (userJpaRepository.existsById(userId)) {
            throw new IllegalArgumentException("User already exists: " + userId);
        }
        requireUnpublishedPassword(password);

        UserEntity entity = new UserEntity();
        entity.setUserId(userId);
        entity.setFirstName(firstName);
        entity.setLastName(lastName);
        entity.setEmail(email);
        entity.setPasswordHash(passwordEncoder.encode(password));
        entity.setStatus(newStatus.name());
        entity.setRoles(roles);

        Instant now = Instant.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        eventPublisher.publishEvent(new AccessChangedEvent());
        return userJpaRepository.save(entity);
    }

    @Transactional
    public UserEntity updateUser(
            String userId, String firstName, String lastName, String email, String status, Set<String> roles) {
        UserEntity entity = userJpaRepository
                .findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        // Compares against what the account holds today, so this covers both
        // directions: granting a role, and stripping one off an administrator.
        requireAdminToChangeRoles(entity.getRoles(), roles);

        entity.setFirstName(firstName);
        entity.setLastName(lastName);
        entity.setEmail(email);
        UserStatus newStatus = UserStatus.parse(status);
        if (newStatus == UserStatus.LOCKED || newStatus == UserStatus.DISABLED) {
            // For good, not only until the account is unlocked again.
            entity.invalidateTokens();
            if (Account.isFromDirectory(entity.getSource())) {
                endSessionsOfAccountsLike(entity);
            }
        }
        entity.setStatus(newStatus.name());
        entity.setRoles(roles);
        entity.setUpdatedAt(Instant.now());

        UserEntity saved = userJpaRepository.save(entity);
        // A role that is taken away here and given again later is one assigned by hand.
        userJpaRepository.forgetDirectoryRolesNotHeld(userId);
        eventPublisher.publishEvent(new AccessChangedEvent());
        return saved;
    }

    /**
     * An account from a directory may be one of several that the person has, and all of them are
     * locked now, see {@code DirectoryAccounts}. This is for the time after it has been unlocked. If
     * one of these accounts is somebody else's after all, they log in once more.
     */
    private void endSessionsOfAccountsLike(UserEntity locked) {
        String name = AccountNames.comparable(locked.getUserId());
        List<String> alike = userJpaRepository.findAllNames().stream()
                .filter(account -> Account.isFromDirectory(account.getSource()))
                .map(AccountName::getUserId)
                .filter(other -> !other.equals(locked.getUserId()) && AccountNames.comparable(other).equals(name))
                .toList();
        userJpaRepository.findAllById(alike).forEach(UserEntity::invalidateTokens);
    }

    @Transactional
    public void deleteUser(String userId) {
        if (!userJpaRepository.existsById(userId)) {
            throw new IllegalArgumentException("User not found: " + userId);
        }
        userJpaRepository.deleteById(userId);
        eventPublisher.publishEvent(new AccessChangedEvent());
    }

    @Transactional
    public void changePassword(String userId, String newPassword) {
        UserEntity entity = userJpaRepository
                .findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        setNewPassword(entity, newPassword);
    }

    @Transactional
    public UserEntity updateProfile(String userId, String firstName, String lastName, String email) {
        UserEntity entity = userJpaRepository
                .findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        entity.setFirstName(firstName);
        entity.setLastName(lastName);
        entity.setEmail(email);
        entity.setUpdatedAt(Instant.now());

        return userJpaRepository.save(entity);
    }

    @Transactional
    public void changePasswordWithVerification(String userId, String currentPassword, String newPassword) {
        UserEntity entity = userJpaRepository
                .findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        if (!isPassword(entity.getUserId(), currentPassword, entity.getPasswordHash())) {
            throw new IllegalArgumentException("Current password is incorrect");
        }

        setNewPassword(entity, newPassword);
    }

    /**
     * The one place an existing account gets a new password, whoever asks for it.
     *
     * <p>Refusing the current password is what gives {@code CHANGE_PASSWORD} its
     * meaning: the status is lifted here, so accepting the same password again would
     * lift it without anything having changed.
     *
     * <p>All tokens of the account end. A password is often changed because somebody
     * else knows it, and they may have logged in with it.
     */
    private void setNewPassword(UserEntity entity, String newPassword) {
        requireUnpublishedPassword(newPassword);
        if (passwordEncoder.matches(newPassword, entity.getPasswordHash())) {
            throw new IllegalArgumentException("The new password must be different from the current one");
        }

        entity.setPasswordHash(passwordEncoder.encode(newPassword));
        entity.invalidateTokens();
        entity.setUpdatedAt(Instant.now());

        if (UserStatus.CHANGE_PASSWORD.name().equals(entity.getStatus())) {
            entity.setStatus(UserStatus.ACTIVE.name());
        }

        userJpaRepository.save(entity);
        eventPublisher.publishEvent(new PasswordChangedEvent(entity.getUserId()));
        eventPublisher.publishEvent(new AccessChangedEvent());
    }

    private static void requireUnpublishedPassword(String password) {
        if (PublishedCredentials.isPassword(password)) {
            throw new IllegalArgumentException(
                    "This password is the public default of earlier MegaRepo versions. Choose a different one");
        }
    }

    /**
     * Verify a user's local password without changing anything. Used to gate
     * access to sensitive account data (e.g. revealing the NuGet API key),
     * mirroring how Sonatype Nexus re-prompts for the password before showing
     * a user's token.
     *
     * <p>Returns {@code false} for users that have no local password hash (e.g.
     * LDAP-backed accounts), since their credentials cannot be verified here.
     */
    public boolean verifyPassword(String userId, String password) {
        if (password == null || password.isEmpty()) {
            return false;
        }
        return userJpaRepository
                .findById(userId)
                .map(UserEntity::getPasswordHash)
                .filter(hash -> hash != null && !hash.isBlank())
                .map(hash -> isPassword(userId, password, hash))
                .orElse(false);
    }

    /** Counted like a login, so that a session somebody has taken over is no way to guess the password. */
    private boolean isPassword(String userId, String password, String hash) {
        LoginRateLimiter.Attempt attempt = rateLimiter.confirmation(userId, password);
        if (!passwordEncoder.matches(password, hash)) {
            return false;
        }
        attempt.succeeded(userId);
        return true;
    }

    /** The roles accounts have from their groups in a directory, by the name of the account. */
    public Map<String, List<String>> rolesFromDirectory() {
        return userJpaRepository.findDirectoryRoles().stream().collect(Collectors.groupingBy(
                DirectoryRole::getUserId, Collectors.mapping(DirectoryRole::getRoleId, Collectors.toList())));
    }

    /**
     * For each account from a directory the others that probably belong to the same person: their
     * names are the same for most directories. Whether they are for this one is only asked at a login.
     */
    public Map<String, List<String>> accountsOfTheSameName() {
        Map<String, List<String>> alike = userJpaRepository.findAllNames().stream()
                .filter(account -> Account.isFromDirectory(account.getSource()))
                .map(AccountName::getUserId)
                .collect(Collectors.groupingBy(AccountNames::comparable));
        Map<String, List<String>> others = new HashMap<>();
        alike.values().stream().filter(names -> names.size() > 1).forEach(names -> names.forEach(name ->
                others.put(name, names.stream().filter(other -> !other.equals(name)).toList())));
        return others;
    }

    public List<UserEntity> findAll() {
        return userJpaRepository.findAll();
    }

    public Optional<UserEntity> findById(String userId) {
        return userJpaRepository.findById(userId);
    }
}
