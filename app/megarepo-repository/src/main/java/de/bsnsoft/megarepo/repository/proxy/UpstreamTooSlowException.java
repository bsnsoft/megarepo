package de.bsnsoft.megarepo.repository.proxy;

/**
 * The upstream does not start to answer within the limited patience of a group
 * ({@link UpstreamPatience}). It may still do so for a request that waits longer.
 */
public class UpstreamTooSlowException extends UpstreamTimeoutException {

    public UpstreamTooSlowException(String message, Throwable cause) {
        super(message, cause);
    }
}
