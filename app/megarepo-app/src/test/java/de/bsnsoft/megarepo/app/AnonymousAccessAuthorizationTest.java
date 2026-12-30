package de.bsnsoft.megarepo.app;

import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.database.entity.AnonymousAccessSettingsEntity;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.AnonymousAccessJpaRepository;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.format.docker.DockerAssets;
import de.bsnsoft.megarepo.format.docker.DockerCoordinateExtractor;
import de.bsnsoft.megarepo.format.docker.DockerGroup;
import de.bsnsoft.megarepo.format.docker.DockerProperties;
import de.bsnsoft.megarepo.format.docker.DockerProxy;
import de.bsnsoft.megarepo.format.docker.DockerRequestHandler;
import de.bsnsoft.megarepo.format.docker.DockerUploads;
import de.bsnsoft.megarepo.repository.ActivityBroadcaster;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.repository.DownloadTracker;
import de.bsnsoft.megarepo.repository.HostedPaths;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import de.bsnsoft.megarepo.repository.assets.AssetRows;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.firewall.FirewallBlockProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallDownloadObserver;
import de.bsnsoft.megarepo.repository.firewall.FirewallEnforcementService;
import de.bsnsoft.megarepo.repository.group.GroupHandler;
import de.bsnsoft.megarepo.repository.nvd.NvdFirewallService;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import de.bsnsoft.megarepo.rest.controller.AuthController;
import de.bsnsoft.megarepo.rest.controller.DockerV2Controller;
import de.bsnsoft.megarepo.security.SecurityConfig;
import de.bsnsoft.megarepo.security.auth.AccessTokens;
import de.bsnsoft.megarepo.security.auth.AnonymousAccessFilter;
import de.bsnsoft.megarepo.security.auth.JwtAuthenticationFilter;
import de.bsnsoft.megarepo.security.auth.JwtTokenProvider;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimitFilter;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.Account;
import de.bsnsoft.megarepo.security.rbac.RepositoryAuthorization;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * What a caller without an account may do: read, while anonymous access is on.
 *
 * <p>Anonymous access is on in a new installation, and for a long time it let
 * everybody upload, overwrite and delete artifacts — the guest passed every
 * {@code authenticated()} rule. Switched off, it still served every download. So both
 * settings are driven here, through the real {@link SecurityConfig} chain and the real
 * credential filters into the real {@link RepositoryRouter}, {@link DockerV2Controller}
 * and {@link DockerRequestHandler}. Only the storage behind them is mocked, and it is
 * asked at the end whether anything reached it.
 *
 * <p>No test here puts an authentication into the security context. How a caller
 * presents itself is the point: the guest comes with nothing, with a token, or with the
 * password of {@code anonymous}, and none of these may make an account out of it.
 */
@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = {SecurityConfig.class, AnonymousAccessAuthorizationTest.TestConfig.class})
class AnonymousAccessAuthorizationTest {

    private static final String HOST = "repo.example.com";
    private static final String PASSWORD = "secret";
    private static final String ARTIFACT = "/repository/raw-hosted/dir/file.txt";
    private static final String TAGS = "/v2/team/app/tags/list";
    private static final String UPLOADS = "/v2/team/app/blobs/uploads/";
    private static final String TOKEN = "/v2/token";
    private static final String TOKEN_IN_REPOSITORY = "/repository/docker-hosted/v2/token";

    /** Every way a client writes: one line per verb and per kind of path. */
    private static final List<Call> WRITES = List.of(
            new Call(HttpMethod.PUT, ARTIFACT),
            new Call(HttpMethod.PUT, "/repository/raw-hosted"),
            new Call(HttpMethod.POST, "/repository/raw-hosted/"),
            new Call(HttpMethod.PATCH, ARTIFACT),
            new Call(HttpMethod.DELETE, ARTIFACT),
            new Call(HttpMethod.POST, UPLOADS),
            new Call(HttpMethod.PATCH, UPLOADS + "0a1b"),
            new Call(HttpMethod.PUT, "/v2/team/app/manifests/1.0"),
            new Call(HttpMethod.DELETE, "/v2/team/app/manifests/1.0"),
            new Call(HttpMethod.POST, "/repository/docker-hosted" + UPLOADS),
            new Call(HttpMethod.DELETE, "/repository/docker-hosted/v2/team/app/manifests/1.0"));

    private static final List<Call> READS = List.of(
            new Call(HttpMethod.GET, ARTIFACT),
            new Call(HttpMethod.HEAD, ARTIFACT),
            new Call(HttpMethod.GET, TAGS),
            new Call(HttpMethod.HEAD, TAGS),
            new Call(HttpMethod.GET, "/repository/docker-hosted" + TAGS));

    /** The ways to show up without an account. */
    enum Guest {
        NO_CREDENTIALS,
        /** What {@code /v2/token} hands to a Docker client without credentials. */
        GUEST_TOKEN,
        GUEST_TOKEN_AS_NUGET_API_KEY,
        /** What it handed out before it knew guest tokens; valid for hours after an update. */
        ACCESS_TOKEN_OF_ANONYMOUS,
        /** Used to be issued by {@code regenerate-token} to a request without credentials. */
        ACCESS_TOKEN_OF_NOBODY,
        PASSWORD_OF_ANONYMOUS
    }

    @Autowired private WebApplicationContext context;
    @Autowired private AnonymousAccessJpaRepository settingsRepository;
    @Autowired private UserJpaRepository userRepository;
    @Autowired private FormatRequestHandler rawHandler;
    @Autowired private AssetStore assetStore;
    @Autowired private AccessTokens accessTokens;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        reset(rawHandler, userRepository);
        clearInvocations(assetStore);
        when(rawHandler.handleHostedGet(any(), anyString(), any())).thenAnswer(call -> new ContentResponse(
                new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8)),
                "text/plain", 7, Map.of(), Map.of()));
        when(rawHandler.handleHostedPut(any(), anyString(), any()))
                .thenAnswer(call -> new CreatedResponse(call.getArgument(1), Map.of()));
        when(rawHandler.handleHostedDelete(any(), anyString(), any()))
                .thenAnswer(call -> new CreatedResponse(call.getArgument(1), Map.of()));

        var anonymous = new UserEntity();
        anonymous.setUserId("anonymous");
        anonymous.setRoles(Set.of("nx-anonymous"));
        when(userRepository.findById("anonymous")).thenReturn(Optional.of(anonymous));
        anonymousAccess(true);
    }

    // ── What a browser may do with an artifact ──────────────────────────

    @Test
    @DisplayName("a page served as an artifact cannot reach the session of the web UI")
    void artifactsAreSandboxed() throws Exception {
        for (Call read : READS) {
            assertThat(send(read, new HttpHeaders()).getHeaders("Content-Security-Policy"))
                    .as("%s", read)
                    .singleElement()
                    .asString()
                    .contains("sandbox")
                    .doesNotContain("allow-same-origin");
        }
        // The web UI itself needs its origin.
        assertThat(send(HttpMethod.GET, "/index.html", new HttpHeaders()).getHeaders("Content-Security-Policy"))
                .singleElement()
                .asString()
                .contains("default-src 'self'")
                .doesNotContain("sandbox");
    }

    // ── Reading and writing ─────────────────────────────────────────────

    @ParameterizedTest
    @EnumSource(Guest.class)
    @DisplayName("anonymous access on: the guest reads and writes nothing")
    void guestReadsOnly(Guest guest) throws Exception {
        for (Call read : READS) {
            assertThat(send(read, headersOf(guest)).getStatus()).as("%s as %s", read, guest).isEqualTo(200);
        }
        assertEveryWriteIsChallenged(guest);
    }

    @ParameterizedTest
    @EnumSource(Guest.class)
    @DisplayName("anonymous access off: the guest neither reads nor writes")
    void noGuestAtAll(Guest guest) throws Exception {
        HttpHeaders headers = headersOf(guest); // fetched while it was still on
        anonymousAccess(false);

        for (Call read : READS) {
            var response = send(read, headers);
            assertThat(response.getStatus()).as("%s as %s", read, guest).isEqualTo(401);
            assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE)).as("%s as %s", read, guest).startsWith("Basic");
        }
        verify(rawHandler, never()).handleHostedGet(any(), anyString(), any());
        assertEveryWriteIsChallenged(guest);
    }

    @Test
    @DisplayName("no settings at all means no anonymous access")
    void missingSettingsMeanOff() throws Exception {
        when(settingsRepository.findById(1)).thenReturn(Optional.empty());

        assertThat(send(HttpMethod.GET, ARTIFACT, new HttpHeaders()).getStatus()).isEqualTo(401);
        assertThat(send(HttpMethod.GET, TAGS, new HttpHeaders()).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("the setting decides, not whether the account it names still exists")
    void deletedAccountDoesNotEndAnonymousAccess() throws Exception {
        when(userRepository.findById("anonymous")).thenReturn(Optional.empty());

        assertThat(send(HttpMethod.GET, ARTIFACT, new HttpHeaders()).getStatus()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("an account reads and writes, whether anonymous access is on or off")
    void accountIsNotAffected(boolean anonymousAccess) throws Exception {
        anonymousAccess(anonymousAccess);
        String token = accessTokenOf("ci");

        for (HttpHeaders headers : List.of(basic("ci", PASSWORD), bearer(token), nugetApiKey(token))) {
            for (Call read : READS) {
                assertThat(send(read, headers).getStatus()).as("%s with %s", read, headers).isEqualTo(200);
            }
            assertThat(send(HttpMethod.PUT, ARTIFACT, headers).getStatus()).as("PUT with %s", headers).isEqualTo(201);
            assertThat(send(HttpMethod.DELETE, ARTIFACT, headers).getStatus())
                    .as("DELETE with %s", headers)
                    .isEqualTo(201);
            assertThat(send(HttpMethod.POST, UPLOADS, headers).getStatus())
                    .as("Docker push with %s", headers)
                    .isEqualTo(202);
        }
    }

    @Test
    @DisplayName("a wrong password is a 401 with a challenge, not a fallback to the guest")
    void wrongPasswordIsNotTheGuest() throws Exception {
        for (String url : List.of(ARTIFACT, TAGS, TOKEN, TOKEN_IN_REPOSITORY)) {
            var response = send(HttpMethod.GET, url, basic("ci", "wrong"));
            assertThat(response.getStatus()).as(url).isEqualTo(401);
            assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE)).as(url).startsWith("Basic");
        }
    }

    /**
     * Anonymous access can be pointed at another account. Its guest is still a guest,
     * but whoever knows the password of that account is a real user of it.
     */
    @Test
    @DisplayName("borrowing another account makes neither the guest an account nor the account a guest")
    void anotherAccountForTheGuest() throws Exception {
        settings(true, "ci");
        HttpHeaders guest = bearer(tokenFrom(send(HttpMethod.GET, TOKEN, new HttpHeaders())));

        assertThat(send(HttpMethod.GET, ARTIFACT, guest).getStatus()).isEqualTo(200);
        assertThat(send(HttpMethod.PUT, ARTIFACT, guest).getStatus()).isEqualTo(401);
        assertThat(send(HttpMethod.POST, "/api/v1/security/auth/refresh", guest).getStatus()).isEqualTo(401);
        assertThat(send(HttpMethod.PUT, ARTIFACT, new HttpHeaders()).getStatus()).isEqualTo(401);

        assertThat(send(HttpMethod.PUT, ARTIFACT, basic("ci", PASSWORD)).getStatus()).isEqualTo(201);
    }

    // ── Docker clients ──────────────────────────────────────────────────

    @Test
    @DisplayName("docker pull without login: 401, guest token, pull")
    void dockerPullWithoutLogin() throws Exception {
        String realm = realmFrom(send(HttpMethod.GET, "/v2/", new HttpHeaders()));
        assertThat(realm).isEqualTo("http://" + HOST + TOKEN_IN_REPOSITORY);

        HttpHeaders token = bearer(tokenFrom(send(HttpMethod.GET, TOKEN_IN_REPOSITORY, new HttpHeaders())));

        assertThat(send(HttpMethod.GET, "/v2/", token).getStatus()).isEqualTo(200);
        assertThat(send(HttpMethod.GET, TAGS, token).getStatus()).isEqualTo(200);
        assertThat(send(HttpMethod.POST, UPLOADS, token).getStatus()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("docker login, push and pull: 401, token for the credentials, both work")
    void dockerPushAndPullWithLogin(boolean anonymousAccess) throws Exception {
        anonymousAccess(anonymousAccess);
        for (String root : List.of("/v2/", "/repository/docker-hosted/v2/")) {
            assertThat(realmFrom(send(HttpMethod.GET, root, new HttpHeaders())))
                    .as("without this 401 the client never sends its credentials")
                    .isEqualTo("http://" + HOST + TOKEN_IN_REPOSITORY);
        }

        for (String endpoint : List.of(TOKEN, TOKEN_IN_REPOSITORY)) {
            HttpHeaders token = bearer(tokenFrom(send(HttpMethod.GET, endpoint, basic("ci", PASSWORD))));

            assertThat(send(HttpMethod.GET, "/v2/", token).getStatus()).isEqualTo(200);
            assertThat(send(HttpMethod.GET, "/repository/docker-hosted/v2/", token).getStatus()).isEqualTo(200);
            assertThat(send(HttpMethod.POST, UPLOADS, token).getStatus()).isEqualTo(202);
            assertThat(send(HttpMethod.GET, TAGS, token).getStatus()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("anonymous access off: no token without credentials")
    void noGuestTokenWhenOff() throws Exception {
        anonymousAccess(false);

        for (String endpoint : List.of(TOKEN, TOKEN_IN_REPOSITORY)) {
            for (HttpHeaders headers : List.of(new HttpHeaders(), basic("anonymous", PASSWORD))) {
                var response = send(HttpMethod.GET, endpoint, headers);
                assertThat(response.getStatus()).as("%s with %s", endpoint, headers).isEqualTo(401);
                assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Basic");
            }
        }
    }

    // ── The management API ──────────────────────────────────────────────

    @ParameterizedTest
    @EnumSource(Guest.class)
    @DisplayName("the guest reaches nothing under /api/v1, the upload endpoint included")
    void guestIsKeptOutOfTheApi(Guest guest) throws Exception {
        for (Call call : List.of(
                new Call(HttpMethod.GET, "/api/v1/repositories"),
                new Call(HttpMethod.POST, "/api/v1/repositories"),
                new Call(HttpMethod.POST, "/api/v1/components/upload"),
                new Call(HttpMethod.GET, "/actuator/metrics"))) {
            assertThat(send(call, headersOf(guest)).getStatus()).as("%s as %s", call, guest).isEqualTo(401);
        }
    }

    @ParameterizedTest
    @EnumSource(Guest.class)
    @DisplayName("no token of an account for the guest, neither renewed nor regenerated")
    void guestGetsNoAccessToken(Guest guest) throws Exception {
        HttpHeaders headers = headersOf(guest);
        assertThat(send(HttpMethod.POST, "/api/v1/security/auth/regenerate-token", headers).getStatus())
                .isEqualTo(401);
        if (headers.getFirst(HttpHeaders.AUTHORIZATION) != null) {
            assertThat(send(HttpMethod.POST, "/api/v1/security/auth/refresh", headers).getStatus())
                    .isEqualTo(401);
        }
    }

    @Test
    @DisplayName("login works for an account and not for anonymous")
    void loginIsForAccounts() throws Exception {
        assertThat(login("anonymous").getStatus()).isEqualTo(401);

        HttpHeaders session = bearer(tokenFrom(login("ci")));
        for (String endpoint : List.of("refresh", "regenerate-token")) {
            var response = send(HttpMethod.POST, "/api/v1/security/auth/" + endpoint, session);
            assertThat(send(HttpMethod.PUT, ARTIFACT, bearer(tokenFrom(response))).getStatus()).isEqualTo(201);
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private void assertEveryWriteIsChallenged(Guest guest) throws Exception {
        HttpHeaders headers = headersOf(guest);
        clearInvocations(rawHandler, assetStore);
        for (Call write : WRITES) {
            var response = send(write, headers);
            assertThat(response.getStatus()).as("%s as %s", write, guest).isEqualTo(401);
            assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE))
                    .as("Maven, NuGet and others send their credentials only after a challenge")
                    .startsWith("Basic");
        }
        verify(rawHandler, never()).handleHostedPut(any(), anyString(), any());
        verify(rawHandler, never()).handleHostedDelete(any(), anyString(), any());
        verifyNoInteractions(assetStore);
    }

    private HttpHeaders headersOf(Guest guest) throws Exception {
        return switch (guest) {
            case NO_CREDENTIALS -> new HttpHeaders();
            case GUEST_TOKEN -> bearer(guestToken());
            case GUEST_TOKEN_AS_NUGET_API_KEY -> nugetApiKey(guestToken());
            case ACCESS_TOKEN_OF_ANONYMOUS ->
                bearer(accessTokenOf("anonymous"));
            case ACCESS_TOKEN_OF_NOBODY ->
                bearer(accessTokenOf("anonymousUser"));
            case PASSWORD_OF_ANONYMOUS -> basic("anonymous", PASSWORD);
        };
    }

    private String accessTokenOf(String userId) {
        return accessTokens
                .issueFor(new UsernamePasswordAuthenticationToken(userId, null, List.of()))
                .orElseThrow();
    }

    /** Fetched with anonymous access on, whatever the test has set, like by a client that came earlier. */
    private String guestToken() throws Exception {
        var current = settingsRepository.findById(1);
        anonymousAccess(true);
        String token = tokenFrom(send(HttpMethod.GET, TOKEN, new HttpHeaders()));
        when(settingsRepository.findById(1)).thenReturn(current);
        return token;
    }

    private void anonymousAccess(boolean enabled) {
        settings(enabled, "anonymous");
    }

    private void settings(boolean enabled, String userId) {
        var settings = new AnonymousAccessSettingsEntity();
        settings.setEnabled(enabled);
        settings.setUserId(userId);
        when(settingsRepository.findById(1)).thenReturn(Optional.of(settings));
    }

    private MockHttpServletResponse login(String user) throws Exception {
        return mockMvc.perform(request(HttpMethod.POST, "/api/v1/security/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(user, PASSWORD)))
                .andReturn()
                .getResponse();
    }

    private MockHttpServletResponse send(Call call, HttpHeaders headers) throws Exception {
        return send(call.method(), call.url(), headers);
    }

    private MockHttpServletResponse send(HttpMethod method, String url, HttpHeaders headers) throws Exception {
        return mockMvc.perform(request(method, url).header(HttpHeaders.HOST, HOST).headers(headers))
                .andReturn()
                .getResponse();
    }

    private static HttpHeaders basic(String user, String password) {
        var headers = new HttpHeaders();
        headers.setBasicAuth(user, password);
        return headers;
    }

    private static HttpHeaders bearer(String token) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    private static HttpHeaders nugetApiKey(String token) {
        var headers = new HttpHeaders();
        headers.set("X-NuGet-ApiKey", token);
        return headers;
    }

    private static String realmFrom(MockHttpServletResponse response) {
        assertThat(response.getStatus()).isEqualTo(401);
        String challenge = response.getHeader(HttpHeaders.WWW_AUTHENTICATE);
        assertThat(challenge).startsWith("Bearer realm=\"");
        return firstGroup("realm=\"([^\"]+)\"", challenge);
    }

    private static String tokenFrom(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        return firstGroup("\"token\":\"([^\"]+)\"", response.getContentAsString());
    }

    private static String firstGroup(String regex, String text) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        assertThat(matcher.find()).as("%s in %s", regex, text).isTrue();
        return matcher.group(1);
    }

    private record Call(HttpMethod method, String url) {
        @Override
        public String toString() {
            return method + " " + url;
        }
    }

    // ── Context ─────────────────────────────────────────────────────────

    @Configuration
    @EnableWebMvc
    static class TestConfig {

        @Bean
        JwtTokenProvider jwtTokenProvider() {
            return new JwtTokenProvider(
                    "test-secret-that-is-long-enough-to-sign-hs256", Duration.ofHours(1));
        }

        @Bean
        AccessTokens accessTokens(JwtTokenProvider tokenProvider, AccessData accessData) {
            return new AccessTokens(tokenProvider, accessData, mock(DirectorySessions.class), Duration.ofDays(30));
        }

        /**
         * Three accounts to have tokens for, and permissions per repository not enforced:
         * RepositoryPermissionMatrixTest is about those.
         */
        @Bean
        AccessData accessData() {
            var accessData = mock(AccessData.class);
            for (String userId : List.of("ci", "anonymous", "anonymousUser")) {
                var account = Optional.of(new Account(userId, Set.of("nx-anonymous"), null, null, false));
                when(accessData.account(userId)).thenReturn(account);
                when(accessData.currentAccount(userId)).thenReturn(account);
            }
            return accessData;
        }

        @Bean
        RepositoryAuthorization repositoryAuthorization(AccessData accessData) {
            return new RepositoryAuthorization(accessData, null, null, null, null, null, "docker-hosted");
        }

        @Bean
        JwtAuthenticationFilter jwtAuthenticationFilter(AccessTokens accessTokens) {
            return new JwtAuthenticationFilter(accessTokens);
        }

        @Bean
        AnonymousAccessFilter anonymousAccessFilter(AnonymousAccessJpaRepository settings, UserJpaRepository users) {
            return new AnonymousAccessFilter(settings, users);
        }

        @Bean
        LoginRateLimiter loginRateLimiter() {
            return mock(LoginRateLimiter.class);
        }

        @Bean
        LoginRateLimitFilter loginRateLimitFilter(LoginRateLimiter rateLimiter) {
            return new LoginRateLimitFilter(rateLimiter);
        }

        /** Two accounts, {@code ci} and {@code anonymous}, both with the read-only role. */
        @Bean
        AuthenticationProvider ldapAwareAuthenticationProvider() {
            return new AuthenticationProvider() {
                @Override
                public Authentication authenticate(Authentication login) {
                    if (!Set.of("ci", "anonymous").contains(login.getName())
                            || !PASSWORD.equals(login.getCredentials())) {
                        throw new BadCredentialsException("Invalid credentials");
                    }
                    return new UsernamePasswordAuthenticationToken(
                            login.getName(), null, List.of(new SimpleGrantedAuthority("ROLE_nx-anonymous")));
                }

                @Override
                public boolean supports(Class<?> authentication) {
                    return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
                }
            };
        }

        @Bean
        AuthController authController(
                AuthenticationProvider provider, AccessTokens accessTokens) {
            return new AuthController(provider, accessTokens);
        }

        @Bean
        GlobalExceptionHandler globalExceptionHandler() {
            return new GlobalExceptionHandler();
        }

        @Bean
        RepositoryRouter repositoryRouter(
                FormatRequestHandler rawHandler,
                AssetStore assetStore,
                JwtTokenProvider tokenProvider,
                AccessTokens accessTokens,
                AuthenticationProvider provider) {
            // Every image exists and has no tags.
            var jdbc = mock(JdbcTemplate.class);
            when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(true);
            var assets = mock(AssetJpaRepository.class);
            when(assetStore.inTransaction(any(), any())).thenAnswer(
                    call -> call.<Function<AssetRows, ?>>getArgument(1).apply(new AssetRows(jdbc)));
            var dockerHandler = new DockerRequestHandler(
                    assets,
                    new DockerAssets(jdbc, assetStore, new DockerCoordinateExtractor()),
                    new DockerUploads(new DockerProperties(
                            new DockerProperties.Gc(Duration.ofHours(24)), new DockerProperties.Proxy(List.of())),
                            mock(TemporaryFiles.class)),
                    mock(DockerProxy.class),
                    assetStore,
                    tokenProvider,
                    accessTokens,
                    provider,
                    mock(DownloadTracker.class),
                    mock(DockerGroup.class));
            var formats = new FormatRegistry();
            formats.register(plugin("raw", rawHandler));
            formats.register(plugin("docker", dockerHandler));

            var repositories = mock(RepositoryConfigService.class);
            when(repositories.getRepository("raw-hosted")).thenReturn(Optional.of(hosted("raw-hosted", "raw")));
            when(repositories.getRepository("docker-hosted"))
                    .thenReturn(Optional.of(hosted("docker-hosted", "docker")));

            var nvdFirewall = mock(NvdFirewallService.class);
            when(nvdFirewall.checkDownload(any(), anyString(), anyString(), anyString()))
                    .thenReturn(NvdFirewallService.CheckResult.allowed());

            return new RepositoryRouter(
                    repositories,
                    formats,
                    mock(GroupHandler.class),
                    mock(AuditService.class),
                    mock(ActivityBroadcaster.class),
                    nvdFirewall,
                    mock(FirewallDownloadObserver.class),
                    mock(FirewallEnforcementService.class),
                    mock(FirewallBlockProperties.class),
                    mock(RoutingRules.class),
                    mock(CallerPermissions.class),
                    new HostedPaths(mock(AssetJpaRepository.class)));
        }

        @Bean
        DockerV2Controller dockerV2Controller(RepositoryRouter router) {
            return new DockerV2Controller(router, "docker-hosted");
        }

        @Bean
        FormatRequestHandler rawHandler() {
            return mock(FormatRequestHandler.class);
        }

        @Bean
        AssetStore assetStore() {
            return mock(AssetStore.class);
        }

        @Bean
        AnonymousAccessJpaRepository anonymousAccessJpaRepository() {
            return mock(AnonymousAccessJpaRepository.class);
        }

        @Bean
        UserJpaRepository userJpaRepository() {
            return mock(UserJpaRepository.class);
        }

        private static FormatPlugin plugin(String format, FormatRequestHandler handler) {
            var plugin = mock(FormatPlugin.class);
            when(plugin.getFormat()).thenReturn(format);
            when(plugin.getAliases()).thenReturn(Set.of());
            when(plugin.getRequestHandler()).thenReturn(handler);
            return plugin;
        }

        private static RepositoryConfig hosted(String name, String format) {
            return new RepositoryConfig(
                    UUID.randomUUID(), name, format, RepositoryType.HOSTED, true, "default", Map.of());
        }
    }
}
