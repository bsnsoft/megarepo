package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.database.repository.UserJpaRepository.AccountName;
import de.bsnsoft.megarepo.security.auth.DirectoryCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Asks the directory about an account that wants to go on with a session. Its password was checked
 * when the session began, but the account may have left a group since, or be gone.
 */
@Component
public class DirectorySessions {

    private static final Logger log = LoggerFactory.getLogger(DirectorySessions.class);

    /** What the directory says. */
    public sealed interface Answer {

        /** The account is there, and has the roles its groups give now. */
        record Confirmed(DirectoryCheck check) implements Answer {}

        /** There is no such account any more, or it is disabled. It has lost the roles of its groups. */
        record Gone() implements Answer {}

        /** The account must not be used, because another one of the same person is locked. */
        record Locked() implements Answer {}

        /** Nobody knows, for example because the directory cannot be reached. */
        record Unknown() implements Answer {}
    }

    private final LdapAuthenticationService directory;
    private final DirectoryAccounts accounts;
    private final DirectoryRoles roles;

    DirectorySessions(LdapAuthenticationService directory, DirectoryAccounts accounts, DirectoryRoles roles) {
        this.directory = directory;
        this.accounts = accounts;
        this.roles = roles;
    }

    /** @param server the one that has confirmed the password, {@code null} if that is not known */
    public Answer ask(String userId, UUID server) {
        LdapAuthenticationService.Standing standing;
        DirectoryAccounts.Found found = null;
        try {
            standing = directory.lookUp(userId, server);
            if (standing.entry() != null) {
                found = accounts.find(standing.entry(), userId);
            }
        } catch (Exception e) {
            log.warn("Could not ask the directory about '{}', who goes on with a session: {}", userId, e.getMessage());
            return new Answer.Unknown();
        }
        if (standing.groups() != null) {
            roles.update(userId, standing.groups());
        }
        if (found == null) {
            log.info("'{}' is {}, so their session is not renewed", userId,
                    standing.disabled() ? "disabled in the directory, or has expired there" : "no longer in the directory");
            return new Answer.Gone();
        }
        if (found.locked().isPresent()) {
            AccountName locked = found.locked().get();
            accounts.reportLocked(userId, locked.getUserId(), locked.getStatus());
            return new Answer.Locked();
        }
        return new Answer.Confirmed(new DirectoryCheck(standing.server(), Instant.now(), found.names()));
    }
}
