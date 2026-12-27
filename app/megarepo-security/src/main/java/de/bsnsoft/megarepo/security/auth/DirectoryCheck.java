package de.bsnsoft.megarepo.security.auth;

import java.time.Instant;
import java.util.UUID;

/**
 * When a directory last said that an account exists and which groups it has. Kept with the
 * authentication of a request, as its details, and in the tokens of the account.
 *
 * @param server the LDAP server in the settings that was asked, {@code null} if that is not known
 */
public record DirectoryCheck(UUID server, Instant at) {}
