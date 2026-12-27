package de.bsnsoft.megarepo.security.ldap;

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

        /** There is no such account any more. It has lost the roles of its groups. */
        record Gone() implements Answer {}

        /** Nobody knows, for example because the directory cannot be reached. */
        record Unknown() implements Answer {}
    }

    private final LdapAuthenticationService directory;
    private final DirectoryRoles roles;

    public DirectorySessions(LdapAuthenticationService directory, DirectoryRoles roles) {
        this.directory = directory;
        this.roles = roles;
    }

    /** @param server the one that has confirmed the password, {@code null} if that is not known */
    public Answer ask(String userId, UUID server) {
        LdapAuthenticationService.Standing standing;
        try {
            standing = directory.lookUp(userId, server);
        } catch (Exception e) {
            log.warn("Could not ask the directory about '{}', who goes on with a session: {}", userId, e.getMessage());
            return new Answer.Unknown();
        }
        if (standing.groups() != null) {
            roles.update(userId, standing.groups());
        }
        if (!standing.exists()) {
            log.info("'{}' is no longer in the directory, so their session is not renewed", userId);
            return new Answer.Gone();
        }
        return new Answer.Confirmed(new DirectoryCheck(standing.server(), Instant.now()));
    }
}
