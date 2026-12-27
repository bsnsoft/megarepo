package de.bsnsoft.megarepo.core.security;

import java.util.Locale;

/**
 * What can be done with a repository, in the words of Nexus.
 *
 * <p>For its content ({@link PrivilegeType#REPOSITORY_VIEW}): {@link #BROWSE} finds and
 * lists, {@link #READ} downloads, {@link #ADD} publishes, {@link #EDIT} replaces what is
 * published, {@link #DELETE} removes it. For its settings
 * ({@link PrivilegeType#REPOSITORY_ADMIN}) the same words mean the repository itself.
 */
public enum RepositoryAction {
    BROWSE,
    READ,
    ADD,
    EDIT,
    DELETE;

    /** As it is written in a privilege. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
