package de.bsnsoft.megarepo.core.format;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

/**
 * What is left of an upload that is refused, for whatever reason. Most clients do not look for an answer
 * before they have sent everything. If the connection closes until then, they report a broken
 * pipe instead of the reason. That goes for Maven, too, which asks first ({@code Expect: 100-continue}):
 * Tomcat tells it to go on before the request gets to the application. It could be made to wait until
 * somebody reads, but would then lose track of the connection wherever an upload is accepted without
 * having been read to the end, as the checksums of Maven are.
 */
public final class RefusedUpload {

    /**
     * How long {@link #drain} goes on. Nobody has to be logged in to get there, and a client that sends
     * slowly or without an end would keep a thread busy for as long as it likes.
     */
    private static final Duration LIMIT = Duration.ofSeconds(30);

    /** A request attribute: {@link #drain} has not come to the end. */
    private static final String STILL_SENDING = RefusedUpload.class.getName() + ".STILL_SENDING";

    private RefusedUpload() {}

    /** Reads the rest of the request; to be called before the answer is written. */
    public static void drain(HttpServletRequest request, HttpServletResponse response) {
        drain(request, response, LIMIT);
    }

    /** With a limit of its own, for tests. */
    public static void drain(HttpServletRequest request, HttpServletResponse response, Duration limit) {
        if (isDrained(request, limit)) {
            return;
        }
        request.setAttribute(STILL_SENDING, true);
        response.setHeader("Connection", "close");
    }

    private static boolean isDrained(HttpServletRequest request, Duration limit) {
        long start = System.nanoTime();
        byte[] discarded = new byte[8192];
        try {
            InputStream body = request.getInputStream();
            while (body.read(discarded) >= 0) {
                if (System.nanoTime() - start > limit.toNanos()) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false; // The client is gone, or has paused for longer than Tomcat waits.
        } catch (IllegalStateException e) {
            return true; // Somebody has read the body already.
        }
    }

    /** Whether the client may still be sending, so that the connection has to be closed after the answer. */
    public static boolean isStillSending(HttpServletRequest request) {
        return request.getAttribute(STILL_SENDING) != null;
    }
}
