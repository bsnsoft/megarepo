package de.bsnsoft.megarepo.app;

import de.bsnsoft.megarepo.app.config.WebConfig;
import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.ActivityBroadcaster;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.repository.HostedPaths;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import de.bsnsoft.megarepo.repository.firewall.FirewallBlockProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallDownloadObserver;
import de.bsnsoft.megarepo.repository.firewall.FirewallEnforcementService;
import de.bsnsoft.megarepo.repository.group.GroupHandler;
import de.bsnsoft.megarepo.repository.nvd.NvdFirewallService;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.rest.controller.DockerV2Controller;
import de.bsnsoft.megarepo.security.SecurityConfig;
import de.bsnsoft.megarepo.security.auth.AnonymousAccessFilter;
import de.bsnsoft.megarepo.security.auth.JwtAuthenticationFilter;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimitFilter;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.RepositoryAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An upload has to reach the format handler byte for byte, whatever
 * {@code Content-Type} the client put on it.
 *
 * <p>{@code curl --data-binary} labels every body
 * {@code application/x-www-form-urlencoded}. Spring's {@code FormContentFilter}
 * believed that label and parsed the body of a PUT as a form, so the handler
 * read an already drained stream and stored an empty file — and answered 201.
 * The multipart resolver did the same to a multipart body.
 *
 * <p>Runs on a real Tomcat with the packaged {@code application.yml} and the
 * real filter chain, because that is where the body was lost: neither MockMvc
 * nor a handler test has a container that drains a request.
 */
@SpringBootTest(
        classes = UploadBodyIntegrityTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UploadBodyIntegrityTest {

    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String MULTIPART = "multipart/form-data; boundary=XX";

    private static final byte[] MULTIPART_BODY =
            ("--XX\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.txt\"\r\n\r\n"
                            + "hello\r\n--XX--\r\n")
                    .getBytes(StandardCharsets.UTF_8);

    @LocalServerPort private int port;

    @Autowired private FormatRegistry formatRegistry;
    @MockitoBean private RepositoryConfigService repositoryConfigService;
    @MockitoBean private GroupHandler groupHandler;
    @MockitoBean private RoutingRules routingRules;
    @MockitoBean private CallerPermissions callerPermissions;
    @MockitoBean private AuditService auditService;
    @MockitoBean private ActivityBroadcaster activityBroadcaster;
    @MockitoBean private NvdFirewallService nvdFirewallService;
    @MockitoBean private FirewallDownloadObserver firewallDownloadObserver;
    @MockitoBean private FirewallEnforcementService firewallEnforcementService;

    private final AtomicReference<byte[]> stored = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        FormatRequestHandler handler = mock(FormatRequestHandler.class);
        when(handler.handleHostedPut(any(), anyString(), any())).thenAnswer(call -> {
            stored.set(call.getArgument(2, HttpServletRequest.class).getInputStream().readAllBytes());
            return new CreatedResponse(call.getArgument(1), Map.of());
        });
        FormatPlugin plugin = mock(FormatPlugin.class);
        when(plugin.getFormat()).thenReturn("raw");
        when(plugin.getRequestHandler()).thenReturn(handler);
        formatRegistry.register(plugin);

        when(repositoryConfigService.getRepository(anyString())).thenAnswer(call -> Optional.of(new RepositoryConfig(
                UUID.randomUUID(), call.getArgument(0), "raw", RepositoryType.HOSTED, true, "default", Map.of())));
    }

    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("a body labelled as a form is stored as it was sent")
    @CsvSource({
        "PUT,   /repository/raw-hosted/x.txt",
        "POST,  /repository/raw-hosted/x.txt",
        "PATCH, /repository/raw-hosted/x.txt",
        "PUT,   /repository/raw-hosted/x.txt?a=b",
        "PUT,   /v2/image/manifests/latest",
        "PATCH, /v2/image/blobs/uploads/0a1b",
        "PUT,   /v2/image/blobs/uploads/0a1b?digest=sha256:00",
    })
    void formLabelledBodyArrivesIntact(String method, String path) throws Exception {
        // Valid as a form, and not reproducible from its parsed parameters.
        byte[] formLike = "a=1&b=two+words&c=%41&&d".getBytes(StandardCharsets.UTF_8);
        assertThat(send(method, path, FORM, formLike).statusCode()).isEqualTo(201);
        assertThat(stored.get()).isEqualTo(formLike);

        // Not a form at all: every byte value, including a broken %-escape.
        byte[] binary = new byte[70_000];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) (i * 31);
        }
        assertThat(send(method, path, FORM, binary).statusCode()).isEqualTo(201);
        assertThat(stored.get()).isEqualTo(binary);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("a multipart body the handler reads as a stream is stored as it was sent")
    @CsvSource({"PUT", "POST"})
    void multipartBodyArrivesIntact(String method) throws Exception {
        assertThat(send(method, "/repository/raw-hosted/x.txt", MULTIPART, MULTIPART_BODY).statusCode())
                .isEqualTo(201);
        assertThat(stored.get()).isEqualTo(MULTIPART_BODY);
    }

    @Test
    @DisplayName("endpoints that do read a form or a file part keep working")
    void formEndpointsKeepWorking() throws Exception {
        HttpResponse<String> form = send(
                "POST", "/api/v1/test/form", FORM, "name=two+words".getBytes(StandardCharsets.UTF_8));
        assertThat(form.body()).isEqualTo("two words");

        HttpResponse<String> multipart = send("POST", "/api/v1/test/file", MULTIPART, MULTIPART_BODY);
        assertThat(multipart.body()).isEqualTo("a.txt:hello");
    }

    private HttpResponse<String> send(String method, String path, String contentType, byte[] body) throws Exception {
        stored.set(null);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .header(HttpHeaders.AUTHORIZATION, "Basic " + HttpHeaders.encodeBasicAuth("dev", "pw", null))
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Configuration
    @EnableAutoConfiguration(
            excludeName = {
                "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
                "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
                "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
                "de.bsnsoft.megarepo.format.docker.config.DockerFormatAutoConfiguration",
                "de.bsnsoft.megarepo.format.maven.config.MavenFormatAutoConfiguration",
                "de.bsnsoft.megarepo.format.npm.config.NpmFormatAutoConfiguration",
                "de.bsnsoft.megarepo.format.nuget.config.NugetFormatAutoConfiguration",
                "de.bsnsoft.megarepo.format.pypi.config.PypiFormatAutoConfiguration",
                "de.bsnsoft.megarepo.format.raw.config.RawFormatAutoConfiguration",
                "de.bsnsoft.megarepo.tasks.config.TaskAutoConfiguration",
            })
    @Import({SecurityConfig.class, WebConfig.class, RepositoryRouter.class, DockerV2Controller.class})
    static class TestApplication {

        @Bean
        FormatRegistry formatRegistry() {
            return new FormatRegistry();
        }

        @Bean
        HostedPaths hostedPaths() {
            return new HostedPaths(mock(AssetJpaRepository.class));
        }

        @Bean
        FirewallBlockProperties firewallBlockProperties() {
            return FirewallBlockProperties.defaults();
        }

        /** Permissions per repository are not enforced here; RepositoryPermissionMatrixTest is about them. */
        @Bean
        RepositoryAuthorization repositoryAuthorization() {
            return new RepositoryAuthorization(mock(AccessData.class), null, null, null, null, null, "docker-hosted");
        }

        @Bean
        JwtAuthenticationFilter jwtAuthenticationFilter() {
            return new JwtAuthenticationFilter(null);
        }

        @Bean
        AnonymousAccessFilter anonymousAccessFilter() {
            // Looks its settings up in the database, which this test does not have.
            return new AnonymousAccessFilter(null, null) {
                @Override
                protected boolean shouldNotFilter(HttpServletRequest request) {
                    return true;
                }
            };
        }

        @Bean
        LoginRateLimitFilter loginRateLimitFilter() {
            return new LoginRateLimitFilter(mock(LoginRateLimiter.class));
        }

        /**
         * One endpoint that reads a form field and one that reads a file part. Functional
         * rather than a controller class, because {@code EndpointAuthorizationInventoryTest}
         * takes every controller it finds for a part of the application.
         */
        @Bean
        RouterFunction<ServerResponse> formEndpoints() {
            return RouterFunctions.route()
                    .POST("/api/v1/test/form", request -> ServerResponse.ok()
                            .body(request.param("name").orElseThrow()))
                    .POST("/api/v1/test/file", request -> {
                        MultipartFile file =
                                ((MultipartHttpServletRequest) request.servletRequest()).getFile("file");
                        return ServerResponse.ok().body(file.getOriginalFilename() + ":"
                                + new String(file.getBytes(), StandardCharsets.UTF_8));
                    })
                    .build();
        }

        /** Named to match the parameter {@code SecurityConfig.filterChain} declares; accepts any password. */
        @Bean
        AuthenticationProvider ldapAwareAuthenticationProvider() {
            return new AuthenticationProvider() {
                @Override
                public Authentication authenticate(Authentication authentication) {
                    return new UsernamePasswordAuthenticationToken(authentication.getName(), null, List.of());
                }

                @Override
                public boolean supports(Class<?> authentication) {
                    return true;
                }
            };
        }
    }
}
