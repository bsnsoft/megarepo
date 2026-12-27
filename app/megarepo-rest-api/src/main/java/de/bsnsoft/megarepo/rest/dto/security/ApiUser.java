package de.bsnsoft.megarepo.rest.dto.security;

import java.util.List;

/**
 * @param roles         all roles of the account
 * @param externalRoles those of them that come from its groups in the directory, and go with them
 * @param sameNameAs    other LDAP accounts that probably belong to the same person, because the names
 *                      differ only in what most directories ignore. If one is locked, none can be used
 */
public record ApiUser(
        String userId,
        String firstName,
        String lastName,
        String emailAddress,
        String source,
        String status,
        boolean readOnly,
        List<String> roles,
        List<String> externalRoles,
        List<String> sameNameAs) {}
