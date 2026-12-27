package de.bsnsoft.megarepo.security.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ACCESS_TOKEN_COOKIE = "access_token";

    /**
     * NuGet push API key header ({@code dotnet nuget push --api-key …}).
     * The API key IS a MegaRepo JWT — same token model as npm's
     * {@code Authorization: Bearer}, just delivered in the header the
     * NuGet client uses.
     */
    private static final String NUGET_API_KEY_HEADER = "X-NuGet-ApiKey";

    private final JwtTokenProvider jwtTokenProvider;

    public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String token = resolveToken(request);

        // A guest token identifies nobody. Whether its bearer may read is up to
        // AnonymousAccessFilter, so switching anonymous access off also ends the
        // tokens that are already out there.
        if (token != null && jwtTokenProvider.validateToken(token) && !jwtTokenProvider.isGuestToken(token)) {
            String userId = jwtTokenProvider.getUserIdFromToken(token);
            Set<String> roles = jwtTokenProvider.getRolesFromToken(token);

            var authorities = roles.stream()
                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                    .toList();

            var authentication = new UsernamePasswordAuthenticationToken(userId, null, authorities);
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }

        filterChain.doFilter(request, response);
    }

    private String resolveToken(HttpServletRequest request) {
        String header = request.getHeader(AUTHORIZATION_HEADER);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            return header.substring(BEARER_PREFIX.length());
        }

        String nugetApiKey = request.getHeader(NUGET_API_KEY_HEADER);
        if (nugetApiKey != null && !nugetApiKey.isBlank()) {
            return nugetApiKey.trim();
        }

        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (ACCESS_TOKEN_COOKIE.equals(cookie.getName())) {
                    return cookie.getValue();
                }
            }
        }

        return null;
    }
}
