package de.bsnsoft.megarepo.security.ldap;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * An entry of a directory.
 *
 * @param dn     where it is in the directory of this server
 * @param names  what the entry itself says it is called, that is all values of the attribute in the
 *               settings of the server. The first one is always the same as long as the values are.
 *               Empty if the server does not tell
 * @param groups the names of its groups, {@code null} if they are not mapped to roles. That is
 *               something else than having no groups, which takes roles away
 * @param server the server in the settings that knows the entry
 */
public record LdapUserInfo(
        String dn, List<String> names, String displayName, String email, Set<String> groups, UUID server) {}
