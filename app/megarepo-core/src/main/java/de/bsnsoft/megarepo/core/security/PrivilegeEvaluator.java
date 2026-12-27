package de.bsnsoft.megarepo.core.security;

import java.util.Collection;

/** Answers whether roles carry a privilege for a repository. */
public interface PrivilegeEvaluator {

    /**
     * Whether one of the roles, or a role nested in it, allows this.
     *
     * @param format the format of the repository, or {@code null} if there is no such
     *     repository; then only privileges for all formats count
     */
    boolean hasPermission(
            Collection<String> roleIds,
            PrivilegeType type,
            RepositoryAction action,
            String format,
            String repositoryName);

    /** Whether the roles allow this for any repository at all. */
    boolean hasPermissionSomewhere(Collection<String> roleIds, PrivilegeType type, RepositoryAction action);
}
