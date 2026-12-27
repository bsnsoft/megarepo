package de.bsnsoft.megarepo.security.ldap;

import java.util.Set;

/**
 * What the directory says about an account.
 *
 * @param groups the names of its groups, {@code null} if they are not mapped to roles. That is
 *               something else than having no groups, which takes roles away
 */
public record LdapUserInfo(String username, String displayName, String email, Set<String> groups) {}
