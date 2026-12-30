package de.bsnsoft.megarepo.security.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Tells a build tool why it is turned away, in every place where one of them looks.
 *
 * <p>Maven prints {@code detail} (RFC 9457), npm and Yarn {@code error}, Docker clients the first of
 * {@code errors}, uv, pnpm and twine the whole body. NuGet prints no body at all, but when it pushes, the
 * header {@code X-NuGet-Warning}. Gradle and pip show the status and nothing else, and so does NuGet if it
 * is refused the index of a repository. Tested with the versions in {@code test-projects/clients}.
 */
public final class ClientRefusal {

    /** NuGet clients print it when they push, whatever the status of the response is. */
    public static final String NUGET_WARNING = "X-NuGet-Warning";

    /** Sent by NuGet clients with every request; recorded from the .NET SDK 10.0.405 and 11.0.101. */
    private static final String NUGET_CLIENT = "X-NuGet-Session-Id";

    /** The addresses of the Docker registry protocol. */
    private static final Pattern REGISTRY = Pattern.compile("(/repository/[^/]+)?/v2(/.*)?");

    /**
     * How long {@link #drain} goes on. Nobody has to be logged in to get there, and a client that sends
     * slowly or without an end would keep a thread busy for as long as it likes.
     */
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(30);

    /** A request attribute: {@link #drain} has not come to the end. {@link RefusedUploadValve} hangs up then. */
    static final String STILL_SENDING = ClientRefusal.class.getName() + ".STILL_SENDING";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ClientRefusal() {}

    /** @param code the code of the Docker registry protocol */
    public static void write(
            HttpServletRequest request, HttpServletResponse response, HttpStatus status, String code, String reason)
            throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", status.getReasonPhrase());
        body.put("status", status.value());
        body.put("detail", reason);
        body.put("error", reason);
        body.put("errors", List.of(Map.of("code", code, "message", reason)));
        byte[] bytes = MAPPER.writeValueAsBytes(body);

        response.setStatus(status.value());
        if (request.getAttribute(STILL_SENDING) != null) {
            response.setHeader(HttpHeaders.CONNECTION, "close");
        }
        if (request.getHeader(NUGET_CLIENT) != null) {
            response.setHeader(NUGET_WARNING, reason);
        }
        // No charset: Maven does not recognize the problem type with a parameter behind it. Docker
        // reads "errors" only if the type is application/json, and prints the body as it is otherwise.
        response.setContentType(REGISTRY.matcher(request.getRequestURI()).matches()
                ? MediaType.APPLICATION_JSON_VALUE
                : MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    /**
     * Reads the rest of a refused upload; to be called before {@link #write}. Most clients do not look
     * for an answer before they have sent everything. If the connection closes until then, they report a
     * broken pipe instead of the reason. That goes for Maven, too, which asks first
     * ({@code Expect: 100-continue}): Tomcat tells it to go on before the request gets here. It could be
     * made to wait until somebody reads, but would then lose track of the connection wherever an upload
     * is accepted without having been read to the end, as the checksums of Maven are.
     */
    public static void drain(HttpServletRequest request) {
        drain(request, DRAIN_LIMIT);
    }

    static void drain(HttpServletRequest request, Duration limit) {
        long start = System.nanoTime();
        byte[] discarded = new byte[8192];
        try {
            InputStream body = request.getInputStream();
            while (body.read(discarded) >= 0) {
                if (System.nanoTime() - start > limit.toNanos()) {
                    request.setAttribute(STILL_SENDING, true);
                    return;
                }
            }
        } catch (IOException e) {
            // The client is gone, or has paused for longer than Tomcat waits.
            request.setAttribute(STILL_SENDING, true);
        } catch (IllegalStateException e) {
            // Somebody has read the body already.
        }
    }
}
