package de.bsnsoft.megarepo.security.rbac;

import java.util.Set;

/**
 * An account that may be used at the moment.
 *
 * @param tokenStamp what its tokens carry, see {@code UserEntity.getTokenStamp}; may be {@code null}
 */
public record Account(String userId, Set<String> roles, String tokenStamp) {
}
