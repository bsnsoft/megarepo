package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.rest.dto.security.LoginRequest;
import de.bsnsoft.megarepo.rest.dto.security.TokenResponse;
import de.bsnsoft.megarepo.security.auth.AccessTokens;
import de.bsnsoft.megarepo.security.auth.GuestAuthenticationToken;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;


@RestController
@RequestMapping("/api/v1/security/auth")
public class AuthController {

    private final AuthenticationProvider authenticationProvider;
    private final AccessTokens accessTokens;
    private final LoginRateLimiter rateLimiter;

    public AuthController(
            AuthenticationProvider authenticationProvider,
            AccessTokens accessTokens,
            LoginRateLimiter rateLimiter) {
        this.authenticationProvider = authenticationProvider;
        this.accessTokens = accessTokens;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/login")
    public ResponseEntity<TokenResponse> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String clientIp = resolveClientIp(httpRequest);

        try {
            Authentication authentication = authenticationProvider.authenticate(
                    new UsernamePasswordAuthenticationToken(request.username(), request.password()));

            // The API knows no guest, so a session as "anonymous" would only collect 401s.
            if (GuestAuthenticationToken.isGuestName(authentication.getName())) {
                throw new BadCredentialsException("The account of anonymous access cannot log in");
            }

            // Successful login — clear any tracked failures for this IP
            rateLimiter.clearFailures(clientIp);

            return tokenFor(authentication);
        } catch (BadCredentialsException e) {
            rateLimiter.recordFailure(clientIp);
            throw e;
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    @PostMapping("/refresh")
    public ResponseEntity<TokenResponse> refresh(@RequestHeader("Authorization") String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new BadCredentialsException("Missing or invalid Authorization header");
        }

        // Renewing a guest token would make an account out of the guest, so it is not accepted.
        Authentication caller = accessTokens
                .authenticate(authHeader.substring("Bearer ".length()))
                .orElseThrow(() -> new BadCredentialsException("Invalid or expired token"));
        return tokenFor(caller);
    }

    private ResponseEntity<TokenResponse> tokenFor(Authentication caller) {
        return ResponseEntity.ok(new TokenResponse(accessTokens
                .issueFor(caller)
                .orElseThrow(() -> new BadCredentialsException("The session has ended, log in again"))));
    }

    /**
     * Regenerate the caller's API key — the same MegaRepo JWT used as the NuGet
     * push API key ({@code dotnet nuget push --api-key …}) and as the npm/Maven
     * bearer token. Issues a fresh token for the currently authenticated user and
     * returns it so the UI can display and copy it.
     *
     * <p>This is reachable as an authenticated request (it relies on the security
     * context, not a token in a header), which lets the UI offer an explicit
     * "Reset API key" action distinct from the silent sliding-session
     * {@code /refresh}. That somebody is logged in is ensured by the filter chain, not
     * here: {@code isAuthenticated()} below is also true for Spring Security's
     * placeholder for a request without credentials.
     *
     * <p>Note: the previous token remains valid until its natural expiry, there is no list
     * of revoked tokens. All tokens of an account end when it is locked or deleted or gets a
     * new password, see {@link AccessTokens}. See the admin guide for the planned
     * persistent personal-access-token model.
     */
    @PostMapping("/regenerate-token")
    public ResponseEntity<TokenResponse> regenerateToken() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new BadCredentialsException("Not authenticated");
        }

        return tokenFor(authentication);
    }
}
