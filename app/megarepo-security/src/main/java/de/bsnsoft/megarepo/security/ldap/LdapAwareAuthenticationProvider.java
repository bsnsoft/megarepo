package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.auth.VerifiedPasswords;
import de.bsnsoft.megarepo.security.auth.VerifiedPasswords.Login;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import javax.naming.NamingException;
import java.util.Optional;

/**
 * Authentication provider for local and LDAP accounts.
 *
 * <p>The two are kept apart by {@code users.source}: a local account is checked against
 * its local password and nothing else. LDAP is asked only for accounts with
 * {@code source="ldap"} and for user names that do not exist yet; on success {@link
 * DirectoryAccounts} decides which account that is.
 */
@Component
public class LdapAwareAuthenticationProvider implements AuthenticationProvider {

    private static final Logger log = LoggerFactory.getLogger(LdapAwareAuthenticationProvider.class);

    private final UserJpaRepository userJpaRepository;
    private final PasswordEncoder passwordEncoder;
    private final LdapAuthenticationService ldapAuthenticationService;
    private final DirectoryAccounts directoryAccounts;
    private final LoginRateLimiter rateLimiter;
    private final VerifiedPasswords verifiedPasswords;

    LdapAwareAuthenticationProvider(
            UserJpaRepository userJpaRepository,
            PasswordEncoder passwordEncoder,
            LdapAuthenticationService ldapAuthenticationService,
            DirectoryAccounts directoryAccounts,
            LoginRateLimiter rateLimiter,
            VerifiedPasswords verifiedPasswords) {
        this.userJpaRepository = userJpaRepository;
        this.passwordEncoder = passwordEncoder;
        this.ldapAuthenticationService = ldapAuthenticationService;
        this.directoryAccounts = directoryAccounts;
        this.rateLimiter = rateLimiter;
        this.verifiedPasswords = verifiedPasswords;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        String username = authentication.getName();
        String password = authentication.getCredentials().toString();

        LoginRateLimiter.Attempt attempt = rateLimiter.attempt(username, password);
        try {
            Login login = verifiedPasswords.findOrCheck(username, password, () -> check(username, password));
            attempt.succeeded(login.account().userId());
            return authentication(login);
        } catch (AuthenticationException e) {
            throw e;
        } catch (RuntimeException e) {
            attempt.undecided();
            throw e;
        }
    }

    private Login check(String username, String password) {
        // 1. A local account is authenticated against the local database only
        Optional<UserEntity> localUser = userJpaRepository.findById(username);
        if (localUser.isPresent()) {
            UserEntity entity = localUser.get();
            UserStatus status = UserStatus.valueOf(entity.getStatus());

            // DISABLED as well: a login through LDAP would make the account active again.
            if (status == UserStatus.LOCKED || status == UserStatus.DISABLED) {
                throw new BadCredentialsException("User account is " + status + ": " + username);
            }

            if (!Account.isFromDirectory(entity.getSource())) {
                // The local password decides alone. Asking the directory as well would let
                // whoever owns an entry of the same name sign in as this account.
                if ((status == UserStatus.ACTIVE || status == UserStatus.CHANGE_PASSWORD)
                        && passwordEncoder.matches(password, entity.getPasswordHash())) {
                    return new Login(Account.of(entity), null);
                }
                throw new BadCredentialsException("Invalid credentials");
            }
        }

        // 2. LDAP, for accounts that came from there and for names not known here yet
        Optional<LdapUserInfo> ldapResult = ldapAuthenticationService.authenticate(username, password);
        if (ldapResult.isPresent()) {
            try {
                return directoryAccounts.signIn(ldapResult.get(), username);
            } catch (NamingException e) {
                log.warn("The directory has confirmed the password of '{}', but not said which accounts belong to it: {}",
                        ldapResult.get().dn(), e.getMessage());
            }
        }

        throw new BadCredentialsException("Invalid credentials");
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }

    private static Authentication authentication(Login login) {
        var authorities = login.account().roles().stream()
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
        var authentication =
                new UsernamePasswordAuthenticationToken(login.account().userId(), null, authorities);
        authentication.setDetails(login.directory());
        return authentication;
    }
}
