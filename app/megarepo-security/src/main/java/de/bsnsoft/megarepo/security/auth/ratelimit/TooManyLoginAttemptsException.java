package de.bsnsoft.megarepo.security.auth.ratelimit;

import org.springframework.security.core.AuthenticationException;

/** The password was not checked, because too many wrong ones came before it. See {@link LoginRateLimiter}. */
public class TooManyLoginAttemptsException extends AuthenticationException {

    private final long retryAfterSeconds;

    public TooManyLoginAttemptsException(long retryAfterSeconds) {
        super("Too many failed login attempts. Please try again later.");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
