package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Authentication provider for local and LDAP accounts.
 *
 * <p>The two are kept apart by {@code users.source}: a local account is checked against
 * its local password and nothing else. LDAP is asked only for accounts with
 * {@code source="ldap"} and for user names that do not exist yet; on success the user is
 * synced to the local database with that source.
 */
@Component
public class LdapAwareAuthenticationProvider implements AuthenticationProvider {

    private static final String SOURCE_LDAP = "ldap";

    private final UserJpaRepository userJpaRepository;
    private final PasswordEncoder passwordEncoder;
    private final LdapAuthenticationService ldapAuthenticationService;
    private final LoginRateLimiter rateLimiter;

    public LdapAwareAuthenticationProvider(
            UserJpaRepository userJpaRepository,
            PasswordEncoder passwordEncoder,
            LdapAuthenticationService ldapAuthenticationService,
            LoginRateLimiter rateLimiter) {
        this.userJpaRepository = userJpaRepository;
        this.passwordEncoder = passwordEncoder;
        this.ldapAuthenticationService = ldapAuthenticationService;
        this.rateLimiter = rateLimiter;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        String username = authentication.getName();
        String password = authentication.getCredentials().toString();

        LoginRateLimiter.Attempt attempt = rateLimiter.attempt(username, password);
        try {
            Authentication authenticated = check(username, password);
            attempt.succeeded(authenticated.getName());
            return authenticated;
        } catch (AuthenticationException e) {
            throw e;
        } catch (RuntimeException e) {
            attempt.undecided();
            throw e;
        }
    }

    private Authentication check(String username, String password) {
        // 1. A local account is authenticated against the local database only
        Optional<UserEntity> localUser = userJpaRepository.findById(username);
        if (localUser.isPresent()) {
            UserEntity entity = localUser.get();
            UserStatus status = UserStatus.valueOf(entity.getStatus());

            if (status == UserStatus.LOCKED) {
                throw new BadCredentialsException("User account is locked: " + username);
            }

            if (!isLdapAccount(entity)) {
                // The local password decides alone. Asking the directory as well would let
                // whoever owns an entry of the same name sign in as this account.
                if ((status == UserStatus.ACTIVE || status == UserStatus.CHANGE_PASSWORD)
                        && passwordEncoder.matches(password, entity.getPasswordHash())) {
                    return buildAuthentication(entity);
                }
                throw new BadCredentialsException("Invalid credentials");
            }
        }

        // 2. LDAP, for accounts that came from there and for names not known here yet
        Optional<LdapUserInfo> ldapResult = ldapAuthenticationService.authenticate(username, password);
        if (ldapResult.isPresent()) {
            UserEntity syncedUser = syncLdapUser(ldapResult.get());
            return buildAuthentication(syncedUser);
        }

        throw new BadCredentialsException("Invalid credentials");
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }

    private Authentication buildAuthentication(UserEntity entity) {
        var authorities = entity.getRoles().stream()
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
        return new UsernamePasswordAuthenticationToken(entity.getUserId(), null, authorities);
    }

    private static boolean isLdapAccount(UserEntity entity) {
        return SOURCE_LDAP.equals(entity.getSource());
    }

    UserEntity syncLdapUser(LdapUserInfo ldapUser) {
        Optional<UserEntity> existing = userJpaRepository.findById(ldapUser.username());
        if (existing.isPresent() && !isLdapAccount(existing.get())) {
            // Created locally while the directory was being asked.
            throw new BadCredentialsException("Invalid credentials");
        }
        Instant now = Instant.now();

        UserEntity entity;
        if (existing.isPresent()) {
            entity = existing.get();
            entity.setEmail(ldapUser.email());
            updateNameFromDisplayName(entity, ldapUser.displayName());
            entity.setStatus(UserStatus.ACTIVE.name());
            if (!ldapUser.groups().isEmpty()) {
                entity.setRoles(new HashSet<>(ldapUser.groups()));
            }
            entity.setUpdatedAt(now);
        } else {
            entity = new UserEntity();
            entity.setUserId(ldapUser.username());
            entity.setEmail(ldapUser.email() != null && !ldapUser.email().isEmpty()
                    ? ldapUser.email()
                    : ldapUser.username() + "@ldap");
            updateNameFromDisplayName(entity, ldapUser.displayName());
            entity.setPasswordHash(passwordEncoder.encode(java.util.UUID.randomUUID().toString()));
            entity.setSource(SOURCE_LDAP);
            entity.setStatus(UserStatus.ACTIVE.name());
            entity.setRoles(
                    ldapUser.groups().isEmpty() ? Set.of("nx-viewer") : new HashSet<>(ldapUser.groups()));
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
        }

        return userJpaRepository.save(entity);
    }

    private void updateNameFromDisplayName(UserEntity entity, String displayName) {
        if (displayName != null && !displayName.isEmpty()) {
            String[] parts = displayName.split("\\s+", 2);
            entity.setFirstName(parts[0]);
            entity.setLastName(parts.length > 1 ? parts[1] : "");
        } else {
            entity.setFirstName(entity.getUserId() != null ? entity.getUserId() : "LDAP");
            entity.setLastName("User");
        }
    }
}
