package de.bsnsoft.megarepo.security.rbac;

import org.springframework.security.authorization.AuthorizationDecision;

/** The answer of {@link RepositoryAuthorization}, with the reason if it is no. */
final class RepositoryAccessDecision extends AuthorizationDecision {

    private static final long serialVersionUID = 1L;

    static final RepositoryAccessDecision GRANTED = new RepositoryAccessDecision(true, null);

    private final String reason;

    private RepositoryAccessDecision(boolean granted, String reason) {
        super(granted);
        this.reason = reason;
    }

    static RepositoryAccessDecision denied(String reason) {
        return new RepositoryAccessDecision(false, reason);
    }

    /** For the client: which permission is missing. */
    String reason() {
        return reason;
    }
}
