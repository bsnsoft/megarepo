package de.bsnsoft.megarepo.security.rbac;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Says which permission is missing, in a form that build tools print. Any other refusal of the
 * chain is answered as before.
 */
public class RepositoryAccessDeniedHandler implements AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(RepositoryAccessDeniedHandler.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AccessDeniedHandler otherRefusals = new AccessDeniedHandlerImpl();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException refusal)
            throws IOException, ServletException {
        if (!(refusal instanceof AuthorizationDeniedException denied)
                || !(denied.getAuthorizationResult() instanceof RepositoryAccessDecision decision)) {
            otherRefusals.handle(request, response, refusal);
            return;
        }
        log.info("Refused {} {} for {}: {}",
                request.getMethod(), request.getRequestURI(), request.getRemoteUser(), decision.reason());
        drain(request);
        boolean api = request.getRequestURI().startsWith("/api/");
        byte[] body = MAPPER.writeValueAsBytes(api ? forApi(decision.reason()) : forBuildTools(decision.reason()));
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(
                api ? MediaType.APPLICATION_JSON_VALUE : MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        // No charset: Maven does not recognize the problem type with a parameter behind it.
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    /**
     * Reads the rest of a refused upload. A client that is still sending when the connection
     * closes reports a broken pipe instead of the reason. One that waits to be told to go on
     * ({@code Expect: 100-continue}) has not started sending and never has to.
     */
    private static void drain(HttpServletRequest request) {
        if (request.getHeader(HttpHeaders.EXPECT) != null) {
            return;
        }
        try {
            request.getInputStream().transferTo(OutputStream.nullOutputStream());
        } catch (IOException | IllegalStateException e) {
            // The client is gone, or the body has been read already.
        }
    }

    /** The fields of {@code ErrorResponse}, which the web UI reads. */
    private static Map<String, Object> forApi(String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", HttpStatus.FORBIDDEN.value());
        body.put("error", HttpStatus.FORBIDDEN.getReasonPhrase());
        body.put("message", reason);
        body.put("timestamp", Instant.now().toString());
        return body;
    }

    /** Maven prints {@code detail} (RFC 9457), npm {@code error}, Docker clients the first of {@code errors}. */
    private static Map<String, Object> forBuildTools(String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", HttpStatus.FORBIDDEN.getReasonPhrase());
        body.put("status", HttpStatus.FORBIDDEN.value());
        body.put("detail", reason);
        body.put("error", reason);
        body.put("errors", List.of(Map.of("code", "DENIED", "message", reason)));
        return body;
    }
}
