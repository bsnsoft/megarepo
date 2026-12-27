package de.bsnsoft.megarepo.core.security;

/**
 * What the caller of the current request may do, for code that serves repositories and has to
 * know. Whether a request is allowed at all is decided before, by the filter chain.
 */
public interface CallerPermissions {

    /**
     * Whether the caller may be told that there is a repository of this name. Whoever may read a
     * group gets what its members hold, but not their names.
     */
    boolean mayKnow(String repositoryName);
}
