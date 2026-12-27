package de.bsnsoft.megarepo.rest.dto.security;

import java.util.List;

/**
 * @param roles         all roles of the account
 * @param externalRoles those of them that come from its groups in the directory, and go with them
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
        List<String> externalRoles) {}
