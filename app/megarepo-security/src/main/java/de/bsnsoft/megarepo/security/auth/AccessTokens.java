package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.security.auth.JwtTokenProvider.AccessToken;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions.Answer;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Issues the tokens of accounts and says whom one stands for.
 *
 * <p>A token proves that somebody logged in, not what they may do: that is read from the
 * account every time ({@link AccessData}). So it ends when the account is locked, disabled or
 * deleted or gets a new password, and a role that is taken away is gone for a running session
 * too, all within {@link AccessData#MAX_AGE a short time}.
 *
 * <p>A token can be exchanged for a new one as long as it is valid, but only until
 * {@code megarepo.security.jwt.max-session} after the login. A stolen token could otherwise be
 * kept alive for ever.
 *
 * <p>Somebody from an LDAP directory can have several accounts, from versions before 0.12.0. If one
 * of them is locked, the tokens of the others end as well.
 *
 * <p>The account of somebody from an LDAP directory says what was true at their last login. So the
 * directory is asked again before their token is exchanged, see {@link DirectorySessions}. If it
 * does not answer, the session goes on, but only until {@link #MAX_WITHOUT_DIRECTORY} after it last
 * did.
 */
@Component
public class AccessTokens {

    /** How long a session goes on without an answer from the directory its account is from. */
    static final Duration MAX_WITHOUT_DIRECTORY = Duration.ofHours(24);

    /** Kept with the authentication of a request that came with a token. */
    private record TokenLogin(Instant loggedInAt, DirectoryCheck directory) {}

    private final JwtTokenProvider tokenProvider;
    private final AccessData accessData;
    private final DirectorySessions directory;
    private final Duration maxSession;

    public AccessTokens(
            JwtTokenProvider tokenProvider,
            AccessData accessData,
            DirectorySessions directory,
            @Value("${megarepo.security.jwt.max-session}") Duration maxSession) {
        this.tokenProvider = tokenProvider;
        this.accessData = accessData;
        this.directory = directory;
        this.maxSession = maxSession;
    }

    /** Who presents this token; empty if it does not (or no longer) stand for an account. */
    public Optional<Authentication> authenticate(String token) {
        return tokenProvider.readAccessToken(token).flatMap(read -> accessData.account(read.userId())
                .filter(account -> Objects.equals(account.tokenStamp(), read.stamp()))
                .filter(account -> !accessData.isLockedUnderAnotherName(
                        account, read.directory() == null ? null : read.directory().accounts()))
                .map(account -> authentication(account, read)));
    }

    /**
     * A token for the caller. One who has just presented a password gets a new session. One who
     * came with a token gets the rest of theirs, and nothing once that is over.
     */
    public Optional<String> issueFor(Authentication caller) {
        if (caller.getDetails() instanceof TokenLogin login) {
            return renew(caller.getName(), login);
        }
        Instant now = Instant.now();
        return issue(caller.getName(), now,
                caller.getDetails() instanceof DirectoryCheck check ? check : null, now.plus(maxSession));
    }

    private Optional<String> renew(String userId, TokenLogin login) {
        Instant sessionEnd = login.loggedInAt().plus(maxSession);
        if (isOver(sessionEnd)) {
            return Optional.empty();
        }
        if (accessData.account(userId).filter(Account::fromDirectory).isEmpty()) {
            return issue(userId, login.loggedInAt(), null, sessionEnd);
        }
        // A token from before 0.12.0 does not say more than when its owner logged in.
        DirectoryCheck last = login.directory() != null
                ? login.directory()
                : new DirectoryCheck(null, login.loggedInAt(), null);
        return switch (directory.ask(userId, last.server())) {
            case Answer.Confirmed(DirectoryCheck check) -> issue(userId, login.loggedInAt(), check, sessionEnd);
            case Answer.Gone() -> Optional.empty();
            case Answer.Locked() -> Optional.empty();
            case Answer.Unknown() -> {
                Instant end = last.at().plus(MAX_WITHOUT_DIRECTORY);
                yield isOver(end)
                        ? Optional.empty()
                        : issue(userId, login.loggedInAt(), last, end.isBefore(sessionEnd) ? end : sessionEnd);
            }
        };
    }

    private static boolean isOver(Instant end) {
        return !end.isAfter(Instant.now());
    }

    private Optional<String> issue(
            String userId, Instant loggedInAt, DirectoryCheck check, Instant validUntil) {
        return accessData.currentAccount(userId).map(account -> tokenProvider.generateAccessToken(
                account.userId(), account.roles(), account.tokenStamp(), loggedInAt, check, validUntil));
    }

    private static Authentication authentication(Account account, AccessToken token) {
        var authentication = new UsernamePasswordAuthenticationToken(
                account.userId(),
                null,
                account.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .toList());
        authentication.setDetails(new TokenLogin(token.loggedInAt(), token.directory()));
        return authentication;
    }
}
