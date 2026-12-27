package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.security.auth.JwtTokenProvider.AccessToken;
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
 */
@Component
public class AccessTokens {

    /** Kept with the authentication of a request that came with a token. */
    private record TokenLogin(Instant loggedInAt) {}

    private final JwtTokenProvider tokenProvider;
    private final AccessData accessData;
    private final Duration maxSession;

    public AccessTokens(
            JwtTokenProvider tokenProvider,
            AccessData accessData,
            @Value("${megarepo.security.jwt.max-session}") Duration maxSession) {
        this.tokenProvider = tokenProvider;
        this.accessData = accessData;
        this.maxSession = maxSession;
    }

    /** Who presents this token; empty if it does not (or no longer) stand for an account. */
    public Optional<Authentication> authenticate(String token) {
        return tokenProvider.readAccessToken(token).flatMap(read -> accessData.account(read.userId())
                .filter(account -> Objects.equals(account.tokenStamp(), read.stamp()))
                .map(account -> authentication(account, read)));
    }

    /**
     * A token for the caller. One who has just presented a password gets a new session. One who
     * came with a token gets the rest of theirs, and nothing once that is over.
     */
    public Optional<String> issueFor(Authentication caller) {
        Instant loggedInAt =
                caller.getDetails() instanceof TokenLogin login ? login.loggedInAt() : Instant.now();
        Instant sessionEnd = loggedInAt.plus(maxSession);
        if (!sessionEnd.isAfter(Instant.now())) {
            return Optional.empty();
        }
        return accessData.currentAccount(caller.getName()).map(account -> tokenProvider.generateAccessToken(
                account.userId(), account.roles(), account.tokenStamp(), loggedInAt, sessionEnd));
    }

    private static Authentication authentication(Account account, AccessToken token) {
        var authentication = new UsernamePasswordAuthenticationToken(
                account.userId(),
                null,
                account.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .toList());
        authentication.setDetails(new TokenLogin(token.loggedInAt()));
        return authentication;
    }
}
