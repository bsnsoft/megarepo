package de.bsnsoft.megarepo.core.security;

/** The two kinds of privileges that are about one repository. */
public enum PrivilegeType {

    /** The content: {@code nx-repository-view-<format>-<repository>-<action>}. */
    REPOSITORY_VIEW("repository-view"),

    /** The repository and its settings: {@code nx-repository-admin-<format>-<repository>-<action>}. */
    REPOSITORY_ADMIN("repository-admin");

    private final String id;

    PrivilegeType(String id) {
        this.id = id;
    }

    /** As it is written in a privilege, and stored as its type. */
    public String id() {
        return id;
    }
}
