package de.bsnsoft.megarepo.security.auth.ratelimit;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;

/**
 * Answers 429 when the {@link LoginRateLimiter} has refused a password, and leaves everything
 * else to the entry point behind it. A 401 would make people correct a password that may well
 * be right.
 */
public class TooManyLoginAttemptsEntryPoint implements AuthenticationEntryPoint {

    private final AuthenticationEntryPoint others;

    public TooManyLoginAttemptsEntryPoint(AuthenticationEntryPoint others) {
        this.others = others;
    }

    @Override
    public void commence(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException, ServletException {
        if (!(authException instanceof TooManyLoginAttemptsException refusal)) {
            others.commence(request, response, authException);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(refusal.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        // Docker clients read "errors", everybody else "message".
        response.getWriter().write(("{\"status\":429,\"error\":\"Too Many Requests\",\"message\":\"%1$s\","
                + "\"errors\":[{\"code\":\"TOOMANYREQUESTS\",\"message\":\"%1$s\"}]}").formatted(refusal.getMessage()));
    }
}
