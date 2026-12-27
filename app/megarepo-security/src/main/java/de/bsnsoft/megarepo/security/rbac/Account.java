package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.database.entity.UserEntity;

import java.util.Set;

/**
 * An account that may be used at the moment.
 *
 * @param tokenStamp what its tokens carry, see {@code UserEntity.getTokenStamp}; may be {@code null}
 * @param passwordHash as it is stored. Means nothing for an account from a directory
 * @param fromDirectory whether an LDAP directory checks its password
 */
public record Account(
        String userId, Set<String> roles, String tokenStamp, String passwordHash, boolean fromDirectory) {

    private static final String SOURCE_LDAP = "ldap";

    public static Account of(UserEntity user) {
        return new Account(user.getUserId(), Set.copyOf(user.getRoles()), user.getTokenStamp(),
                user.getPasswordHash(), SOURCE_LDAP.equals(user.getSource()));
    }

    /** Without the hash, which has no business in a log. */
    @Override
    public String toString() {
        return "Account[" + userId + ", roles=" + roles + "]";
    }
}
