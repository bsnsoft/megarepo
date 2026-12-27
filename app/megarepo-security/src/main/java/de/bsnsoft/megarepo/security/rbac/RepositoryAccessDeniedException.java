package de.bsnsoft.megarepo.security.rbac;

import org.springframework.security.access.AccessDeniedException;

/** A refusal behind the filter chain. Its message is meant for the client. */
public class RepositoryAccessDeniedException extends AccessDeniedException {

    private static final long serialVersionUID = 1L;

    public RepositoryAccessDeniedException(String message) {
        super(message);
    }
}
