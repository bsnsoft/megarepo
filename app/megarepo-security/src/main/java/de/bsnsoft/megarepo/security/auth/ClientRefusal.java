package de.bsnsoft.megarepo.security.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tells a build tool why it is turned away, in every place where one of them looks.
 *
 * <p>Maven prints {@code detail} (RFC 9457), npm and Yarn {@code error}, Docker clients the first of
 * {@code errors}, uv, pnpm and twine the whole body. NuGet prints no body at all, only the header
 * {@code X-NuGet-Warning}. Gradle and pip show the status and nothing else.
 */
public final class ClientRefusal {

    /** NuGet clients print it, whatever the status of the response is. */
    public static final String NUGET_WARNING = "X-NuGet-Warning";

    /** Sent by NuGet clients with every request. */
    private static final String NUGET_CLIENT = "X-NuGet-Session-Id";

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
        if (request.getHeader(NUGET_CLIENT) != null) {
            response.setHeader(NUGET_WARNING, reason);
        }
        // No charset: Maven does not recognize the problem type with a parameter behind it.
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }
}
