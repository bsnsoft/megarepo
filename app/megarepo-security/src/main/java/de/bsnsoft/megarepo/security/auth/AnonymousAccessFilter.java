package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.database.entity.AnonymousAccessSettingsEntity;
import de.bsnsoft.megarepo.database.repository.AnonymousAccessJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Turns a request without an account into the guest, if anonymous access is on.
 *
 * <p>Runs after every filter that reads credentials, so it has the last word on who
 * is a guest: also somebody who logged in as {@code anonymous}. It only says who is
 * calling; what a guest may do is decided in {@code SecurityConfig}.
 */
@Component
public class AnonymousAccessFilter extends OncePerRequestFilter {

    /** The management API ({@code /api/v1/**}) knows no guest and always needs an account. */
    private static final RequestMatcher GUEST_PATHS = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher("/repository/**"),
            PathPatternRequestMatcher.withDefaults().matcher("/v2/**"));

    private final AnonymousAccessJpaRepository anonymousAccessJpaRepository;
    private final UserJpaRepository userJpaRepository;

    public AnonymousAccessFilter(
            AnonymousAccessJpaRepository anonymousAccessJpaRepository, UserJpaRepository userJpaRepository) {
        this.anonymousAccessJpaRepository = anonymousAccessJpaRepository;
        this.userJpaRepository = userJpaRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller == null || GuestAuthenticationToken.isGuestName(caller.getName())) {
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(guestFor(request));
            SecurityContextHolder.setContext(context);
        }

        filterChain.doFilter(request, response);
    }

    /** The guest, or {@code null} where there is none: other paths, or anonymous access is off. */
    private GuestAuthenticationToken guestFor(HttpServletRequest request) {
        if (!GUEST_PATHS.matches(request)) {
            return null;
        }
        return anonymousAccessJpaRepository
                .findById(1)
                .filter(AnonymousAccessSettingsEntity::isEnabled)
                .map(settings -> new GuestAuthenticationToken(settings.getUserId(), rolesOf(settings.getUserId())))
                .orElse(null);
    }

    private List<SimpleGrantedAuthority> rolesOf(String userId) {
        return userJpaRepository
                .findById(userId)
                .map(user -> user.getRoles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .toList())
                .orElse(List.of());
    }
}
