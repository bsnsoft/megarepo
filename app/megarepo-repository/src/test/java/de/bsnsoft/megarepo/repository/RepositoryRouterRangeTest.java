package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.EmptyResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.firewall.FirewallBlockProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallDownloadObserver;
import de.bsnsoft.megarepo.repository.firewall.FirewallEnforcementService;
import de.bsnsoft.megarepo.repository.group.GroupHandler;
import de.bsnsoft.megarepo.repository.nvd.NvdFirewallService;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Partial downloads, and responses that are neither a file nor a stored artifact. */
class RepositoryRouterRangeTest {

    private static final Map<String, String> OFFERS_RANGES = Map.of("Accept-Ranges", "bytes", "ETag", "\"v1\"");

    private final FormatRequestHandler handler = mock(FormatRequestHandler.class);
    private final AuditService auditService = mock(AuditService.class);
    private RepositoryRouter router;

    @BeforeEach
    void setUp() {
        var plugin = mock(FormatPlugin.class);
        when(plugin.getRequestHandler()).thenReturn(handler);
        var formats = mock(FormatRegistry.class);
        when(formats.getPlugin("docker")).thenReturn(plugin);
        var repositories = mock(RepositoryConfigService.class);
        when(repositories.getRepository("repo")).thenReturn(Optional.of(new RepositoryConfig(
                UUID.randomUUID(), "repo", "docker", RepositoryType.HOSTED, true, "default", Map.of())));
        var nvdFirewall = mock(NvdFirewallService.class);
        when(nvdFirewall.checkDownload(any(), anyString(), anyString(), anyString()))
                .thenReturn(NvdFirewallService.CheckResult.allowed());
        router = new RepositoryRouter(
                repositories, formats, mock(GroupHandler.class), auditService, mock(ActivityBroadcaster.class),
                nvdFirewall, mock(FirewallDownloadObserver.class), mock(FirewallEnforcementService.class),
                FirewallBlockProperties.defaults(), mock(RoutingRules.class), mock(CallerPermissions.class),
                new HostedPaths(mock(AssetJpaRepository.class)));
        var user = new TestingAuthenticationToken("user", "password", "ROLE_USER");
        SecurityContextHolder.getContext().setAuthentication(user);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest(name = "{0} -> {1} {2}")
    @DisplayName("a range is answered with that part of the file")
    @CsvSource(nullValues = "-", value = {
        "bytes=0-3,     206, 0123,       bytes 0-3/10",
        "bytes=4-,      206, 456789,     bytes 4-9/10",
        "bytes=-2,      206, 89,         bytes 8-9/10",
        "bytes=-99,     206, 0123456789, bytes 0-9/10",
        "bytes=8-99,    206, 89,         bytes 8-9/10",
        "bytes=10-,     416, '',         bytes */10",
        "bytes=-0,      416, '',         bytes */10",
        // Not a single range: the whole file is a valid answer to that.
        "'bytes=0-1,4-5', 200, 0123456789, -",
        "bytes=5-2,     200, 0123456789, -",
        "lines=1-2,     200, 0123456789, -",
        "bytes=-,       200, 0123456789, -",
    })
    void ranges(String range, int status, String body, String contentRange) throws Exception {
        var response = get(OFFERS_RANGES, Map.of("Range", range));

        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentAsString()).isEqualTo(body);
        assertThat(response.getHeader("Content-Range")).isEqualTo(contentRange);
        assertThat(response.getContentLength()).isEqualTo(body.length());
    }

    @Test
    @DisplayName("If-Range: the part if the file is still the same, otherwise the new file")
    void ifRange() throws Exception {
        assertThat(get(OFFERS_RANGES, Map.of("Range", "bytes=4-", "If-Range", "\"v1\"")).getStatus()).isEqualTo(206);
        assertThat(get(OFFERS_RANGES, Map.of("Range", "bytes=4-", "If-Range", "\"v0\"")).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("a format that does not offer ranges sends the whole file")
    void rangeNotOffered() throws Exception {
        var response = get(Map.of(), Map.of("Range", "bytes=0-3"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).isEqualTo("0123456789");
    }

    @Test
    @DisplayName("an accepted step of an upload has its own status and is no upload in the audit log")
    void emptyResponse() throws Exception {
        when(handler.handleHostedPut(any(), anyString(), any()))
                .thenReturn(new EmptyResponse(202, Map.of("Range", "0-5")));
        var response = new MockHttpServletResponse();

        router.handlePatch("repo", new MockHttpServletRequest("PATCH", "/repository/repo/v2/x"), response);

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader("Range")).isEqualTo("0-5");
        verifyNoInteractions(auditService);
    }

    @Test
    @DisplayName("a delete that found nothing is not in the audit log")
    void failedDelete() throws Exception {
        when(handler.handleHostedDelete(any(), anyString(), any()))
                .thenReturn(new ErrorResponseWithHeaders(404, "unknown", Map.of(), "{}"));
        var response = new MockHttpServletResponse();

        router.handleDelete("repo", new MockHttpServletRequest("DELETE", "/repository/repo/v2/x"), response);

        assertThat(response.getStatus()).isEqualTo(404);
        verifyNoInteractions(auditService);
    }

    private MockHttpServletResponse get(Map<String, String> offered, Map<String, String> requested) throws Exception {
        byte[] file = "0123456789".getBytes(StandardCharsets.US_ASCII);
        FormatResponse content = new ContentResponse(
                new ByteArrayInputStream(file), "application/octet-stream", file.length, offered, Map.of());
        when(handler.handleHostedGet(any(), anyString(), any())).thenReturn(content);
        var request = new MockHttpServletRequest("GET", "/repository/repo/v2/x");
        requested.forEach(request::addHeader);
        var response = new MockHttpServletResponse();
        router.handleGet("repo", request, response);
        return response;
    }
}
