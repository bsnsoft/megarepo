package de.bsnsoft.megarepo.security.auth;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * When a directory last said that an account exists and which groups it has. Kept with the
 * authentication of a request, as its details, and in the tokens of the account.
 *
 * @param server the LDAP server in the settings that was asked, {@code null} if that is not known
 * @param accounts the names of all accounts that belong to the same entry in the directory, this
 *     one included. If one of them is locked, none may be used. {@code null} if the directory has
 *     not been asked for them
 */
public record DirectoryCheck(UUID server, Instant at, Set<String> accounts) {}
