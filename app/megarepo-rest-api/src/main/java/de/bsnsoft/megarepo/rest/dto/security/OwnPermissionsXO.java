package de.bsnsoft.megarepo.rest.dto.security;

/**
 * What the caller may do that does not depend on an existing repository.
 *
 * @param enforced whether permissions per repository are enforced at all
 */
public record OwnPermissionsXO(boolean enforced, boolean createRepositories) {}
