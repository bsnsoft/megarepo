package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import de.bsnsoft.megarepo.rest.dto.security.TokenResponse;
import de.bsnsoft.megarepo.security.auth.AccessTokens;
import de.bsnsoft.megarepo.security.auth.JwtTokenProvider;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests the "Reset API key" endpoint: an authenticated caller exchanges their
 * security context for a fresh MegaRepo JWT (the NuGet/npm/Maven API key).
 */
class AuthControllerRegenerateTokenTest {

    private final AccessData accessData = mock(AccessData.class);

    private MockMvc mockMvc;
    private AccessTokens accessTokens;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        var account = new Account("alice", Set.of("nx-admin", "nx-deploy"), "stamp", "hash", false);
        when(accessData.currentAccount("alice")).thenReturn(Optional.of(account));
        when(accessData.account("alice")).thenReturn(Optional.of(account));
        accessTokens = new AccessTokens(
                new JwtTokenProvider("test-secret-that-is-long-enough-to-sign-hs256", Duration.ofHours(12)),
                accessData,
                mock(DirectorySessions.class),
                Duration.ofDays(30));
        var controller = new AuthController(
                mock(AuthenticationProvider.class), accessTokens);
        mockMvc = Jackson2MockMvc.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void regenerateToken_issuesFreshValidTokenForAuthenticatedUser() throws Exception {
        var auth = new UsernamePasswordAuthenticationToken(
                "alice", null,
                List.of(new SimpleGrantedAuthority("ROLE_nx-admin"),
                        new SimpleGrantedAuthority("ROLE_nx-deploy")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        var result = mockMvc.perform(post("/api/v1/security/auth/regenerate-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();

        TokenResponse response = objectMapper.readValue(
                result.getResponse().getContentAsString(), TokenResponse.class);

        // The issued token must be a valid MegaRepo JWT carrying the caller's identity + roles.
        var caller = accessTokens.authenticate(response.token()).orElseThrow();
        assertEquals("alice", caller.getName());
        assertEquals(Set.of("ROLE_nx-admin", "ROLE_nx-deploy"),
                caller.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet()));
    }

    @Test
    void regenerateToken_unauthenticated_returns401() throws Exception {
        // No authentication in the security context.
        mockMvc.perform(post("/api/v1/security/auth/regenerate-token"))
                .andExpect(status().isUnauthorized());
    }
}
