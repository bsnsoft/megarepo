package de.bsnsoft.megarepo.rest.dto.repository;

/**
 * What the caller may do with a repository, for the web UI to hide the rest. Every request is
 * checked again when it is made.
 */
public record RepositoryPermissionsXO(
        boolean upload, boolean deleteArtifacts, boolean changeSettings, boolean deleteRepository) {}
