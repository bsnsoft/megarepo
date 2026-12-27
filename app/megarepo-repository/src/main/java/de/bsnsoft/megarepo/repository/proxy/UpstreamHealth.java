package de.bsnsoft.megarepo.repository.proxy;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLException;

/**
 * Whether the upstreams of the proxy repositories answer, as seen by the last request to
 * each of them.
 *
 * <p>Clients often do not notice: what is in the cache is still delivered, and a group asks
 * its next member. So somebody has to be told who can do something about it.
 *
 * <p>Unlike {@link UpstreamAvailability}, which feeds it and only asks whether anybody is there,
 * this includes upstreams that answer with an error or refuse the login.
 *
 * <p>Kept in memory, by each instance for itself. After a start nothing is known until the
 * first request, and that is what {@link #NONE} says.
 */
public class UpstreamHealth {

    public static final Status NONE = new Status(null, null, null);

    private final Map<UUID, Status> byRepository = new ConcurrentHashMap<>();

    /**
     * @param lastSuccess when the upstream last gave a usable answer, {@code null} if it has not
     * @param lastFailure when it last did not
     * @param problem     what was wrong then, as the end of a sentence about the upstream
     */
    public record Status(Instant lastSuccess, Instant lastFailure, String problem) {

        public boolean isFailing() {
            return lastFailure != null && (lastSuccess == null || lastFailure.isAfter(lastSuccess));
        }

        public boolean isKnown() {
            return lastSuccess != null || lastFailure != null;
        }
    }

    public Status of(UUID repositoryId) {
        return byRepository.getOrDefault(repositoryId, NONE);
    }

    /**
     * The upstream has answered. That it does not have a file is an answer like any other;
     * and a 403 says nothing, because some storages send it for files that do not exist.
     */
    public void answered(UUID repositoryId, int status) {
        switch (status) {
            case 401 -> failed(repositoryId, "does not accept the credentials (HTTP 401)");
            case 403 -> { }
            case 407 -> failed(repositoryId, "cannot be reached: the outbound proxy wants a login (HTTP 407)");
            case 429 -> failed(repositoryId, "refuses more requests for now (HTTP 429)");
            default -> {
                if (status >= 500) {
                    failed(repositoryId, "answers with an error (HTTP " + status + ")");
                } else {
                    byRepository.compute(repositoryId, (id, before) -> before == null
                            ? new Status(Instant.now(), null, null)
                            : new Status(Instant.now(), before.lastFailure(), before.problem()));
                }
            }
        }
    }

    /** There was no answer. */
    public void failed(UUID repositoryId, Exception reason) {
        failed(repositoryId, describe(reason));
    }

    public void failed(UUID repositoryId, String problem) {
        byRepository.compute(repositoryId, (id, before) ->
                new Status(before == null ? null : before.lastSuccess(), Instant.now(), problem));
    }

    private static String describe(Exception reason) {
        for (Throwable cause = reason; cause != null; cause = cause.getCause()) {
            if (cause instanceof UnknownHostException || cause instanceof UnresolvedAddressException) {
                return "cannot be reached: its host name is not known";
            }
            if (cause instanceof HttpConnectTimeoutException) {
                return "cannot be reached: no connection within the time limit";
            }
            if (cause instanceof HttpTimeoutException || cause instanceof UpstreamTimeoutException) {
                return "does not answer within the time limit";
            }
            if (cause instanceof SSLException) {
                return "cannot be reached: no secure connection (" + cause.getMessage() + ")";
            }
            if (cause instanceof ConnectException && cause.getCause() == null) {
                return "cannot be reached: the connection is refused";
            }
        }
        return "cannot be reached: " + (reason.getMessage() == null ? reason.getClass().getSimpleName() : reason.getMessage());
    }
}
