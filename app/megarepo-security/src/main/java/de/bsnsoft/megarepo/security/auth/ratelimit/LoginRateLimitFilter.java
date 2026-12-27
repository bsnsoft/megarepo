package de.bsnsoft.megarepo.security.auth.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Tells the {@link LoginRateLimiter} from where a request with a password comes. It counts and
 * refuses where the password is checked, and there nobody knows the request any more.
 *
 * <p>The address is the one of the connection, or what a trusted reverse proxy says about it;
 * {@code X-Forwarded-For} is never read here.
 */
@Component
public class LoginRateLimitFilter extends OncePerRequestFilter {

    private static final String LOGIN_PATH = "/api/v1/security/auth/login";
    private static final String BASIC = "Basic ";

    private final LoginRateLimiter rateLimiter;

    public LoginRateLimitFilter(LoginRateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!sendsPassword(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        rateLimiter.enter(request.getRemoteAddr());
        try {
            filterChain.doFilter(request, response);
        } finally {
            rateLimiter.leave();
        }
    }

    private static boolean sendsPassword(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.regionMatches(true, 0, BASIC, 0, BASIC.length())
                || "POST".equalsIgnoreCase(request.getMethod()) && LOGIN_PATH.equals(request.getRequestURI());
    }
}
