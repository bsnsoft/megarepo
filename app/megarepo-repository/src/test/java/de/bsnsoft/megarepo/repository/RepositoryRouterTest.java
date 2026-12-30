package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.format.CanonicalPaths;
import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.RefusedUpload;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.firewall.FirewallAction;
import de.bsnsoft.megarepo.core.firewall.FirewallFailMode;
import de.bsnsoft.megarepo.core.firewall.FirewallMode;
import de.bsnsoft.megarepo.core.firewall.FirewallRuleType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.firewall.FirewallDecision;
import de.bsnsoft.megarepo.repository.firewall.FirewallDownloadObserver;
import de.bsnsoft.megarepo.repository.firewall.FirewallEnforcementService;
import de.bsnsoft.megarepo.repository.firewall.FirewallBlockProperties;
import de.bsnsoft.megarepo.repository.firewall.FirewallEvaluation;
import de.bsnsoft.megarepo.repository.firewall.FirewallRepositorySettings;
import de.bsnsoft.megarepo.repository.firewall.FirewallRequestContext;
import de.bsnsoft.megarepo.repository.firewall.FirewallRuleViolation;
import de.bsnsoft.megarepo.repository.group.GroupHandler;
import de.bsnsoft.megarepo.repository.nvd.NvdFirewallService;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.Mockito;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RepositoryRouterTest {

    @Mock
    private RepositoryConfigService repositoryConfigService;

    @Mock
    private FormatRegistry formatRegistry;

    @Mock
    private FormatPlugin formatPlugin;

    @Mock
    private FormatRequestHandler formatRequestHandler;

    @Mock
    private GroupHandler groupHandler;

    @Mock
    private AuditService auditService;

    @Mock
    private RoutingRules routingRules;

    @Mock
    private CallerPermissions caller;

    @Mock
    private ActivityBroadcaster activityBroadcaster;

    @Mock
    private NvdFirewallService nvdFirewallService;

    @Mock
    private FirewallDownloadObserver firewallDownloadObserver;

    @Mock
    private FirewallEnforcementService firewallEnforcementService;

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    private RepositoryRouter router;

    @BeforeEach
    void setUp() {
        Mockito.lenient().when(nvdFirewallService.checkDownload(Mockito.any(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(NvdFirewallService.CheckResult.allowed());
        // The shipped default: the enforcement master switch is off, so the
        // enforcement path declines to decide and the observation path runs.
        // The router calls the overload that carries the repository type, so
        // that is the one a default has to be stubbed for — a stub on the
        // four-argument form would leave the real call answering null.
        Mockito.lenient().when(firewallEnforcementService.evaluate(
                        Mockito.any(), Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.any()))
                .thenAnswer(invocation -> notEnforcing(invocation.getArgument(3)));
        Mockito.lenient().when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        Mockito.lenient().when(caller.mayKnow(Mockito.any())).thenReturn(true);
        router = new RepositoryRouter(repositoryConfigService, formatRegistry, groupHandler, auditService, activityBroadcaster, nvdFirewallService, firewallDownloadObserver, firewallEnforcementService, FirewallBlockProperties.defaults(), routingRules, caller, new HostedPaths(assetRepository));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void setAuthenticated() {
        var auth = new TestingAuthenticationToken("testuser", "password", "ROLE_USER");
        auth.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    void handleGet_repositoryNotFound() throws IOException {
        when(request.getRequestURI()).thenReturn("/repository/missing/some/path");
        when(repositoryConfigService.getRepository("missing")).thenReturn(Optional.empty());

        router.handleGet("missing", request, response);

        verify(response).sendError(eq(404), anyString());
    }

    @Test
    void handleGet_repositoryOffline() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, false, "default", Map.of());
        when(request.getRequestURI()).thenReturn("/repository/my-repo/some/path");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));

        router.handleGet("my-repo", request, response);

        verify(response).sendError(eq(503), anyString());
    }

    @Test
    void handleGet_hosted_contentResponse() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var contentResponse = new FormatResponse.ContentResponse(
                new ByteArrayInputStream(data),
                "application/java-archive",
                data.length,
                Map.of(),
                Map.of("sha1", "abc123", "md5", "def456"));

        when(request.getRequestURI()).thenReturn("/repository/my-repo/com/example/artifact.jar");
        when(request.getMethod()).thenReturn("GET");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("com/example/artifact.jar"), eq(request)))
                .thenReturn(contentResponse);

        var outputBuffer = new ByteArrayOutputStream();
        var servletOutputStream = new TestServletOutputStream(outputBuffer);
        when(response.getOutputStream()).thenReturn(servletOutputStream);

        router.handleGet("my-repo", request, response);

        verify(response).setStatus(200);
        verify(response).setContentType("application/java-archive");
        verify(response).setHeader("ETag", "\"abc123\"");
        verify(response).setHeader("X-Checksum-Sha1", "abc123");
        verify(response).setHeader("X-Checksum-Md5", "def456");
        assertArrayEquals(data, outputBuffer.toByteArray());
    }

    @Test
    void handleGet_contentResponse_notifiesFirewallObserverAfterServing() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        givenServedArtifact(repo, data, new ByteArrayOutputStream());

        router.handleGet("my-repo", request, response);

        var captor = ArgumentCaptor.forClass(FirewallRequestContext.class);
        verify(firewallDownloadObserver)
                .observeDownload(eq(repo.id()), eq("my-repo"), eq("com/example/artifact.jar"), captor.capture());
        assertEquals("com/example/artifact.jar", captor.getValue().path());
        assertEquals("GET", captor.getValue().method());
    }

    /**
     * The Phase 1 promise, as a test: AUDIT records and serves anyway, and a
     * firewall that is broken outright still cannot cost a client its artifact.
     * The hook sits behind the completed response, so the bytes are already out
     * by the time it runs — this asserts that the exception does not undo them.
     */
    @Test
    void handleGet_firewallObserverThrows_downloadIsStillComplete() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var outputBuffer = new ByteArrayOutputStream();
        givenServedArtifact(repo, data, outputBuffer);
        Mockito.doThrow(new RuntimeException("firewall is broken"))
                .when(firewallDownloadObserver)
                .observeDownload(Mockito.any(), Mockito.anyString(), Mockito.anyString(), Mockito.any());

        assertDoesNotThrow(() -> router.handleGet("my-repo", request, response));

        verify(response).setStatus(200);
        assertArrayEquals(data, outputBuffer.toByteArray());
    }

    @Test
    void handleGet_nvdFirewallBlocks_noFirewallObservation() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var contentResponse = new FormatResponse.ContentResponse(
                new ByteArrayInputStream(data), "application/java-archive", data.length, Map.of(), Map.of());

        when(request.getRequestURI()).thenReturn("/repository/my-repo/com/example/artifact.jar");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("com/example/artifact.jar"), eq(request)))
                .thenReturn(contentResponse);
        when(response.getWriter()).thenReturn(new java.io.PrintWriter(new java.io.StringWriter()));
        when(nvdFirewallService.checkDownload(Mockito.any(), Mockito.anyString(), Mockito.anyString(), Mockito.anyString()))
                .thenReturn(new NvdFirewallService.CheckResult(true, 10.0, java.util.List.of()));

        router.handleGet("my-repo", request, response);

        verify(response).setStatus(403);
        verify(firewallDownloadObserver, never())
                .observeDownload(Mockito.any(), Mockito.anyString(), Mockito.anyString(), Mockito.any());
    }

    /**
     * The switch, from the router's side: when enforcement says "blocked", the
     * bytes must not reach the client and the response has to explain itself.
     */
    @Test
    void handleGet_firewallEnforcementBlocks_403WithReadableBodyAndNoContent() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var outputBuffer = new ByteArrayOutputStream();
        givenRequestedArtifact(repo, data);

        var bodyWriter = new java.io.StringWriter();
        when(response.getWriter()).thenReturn(new java.io.PrintWriter(bodyWriter));
        when(firewallEnforcementService.evaluate(
                        Mockito.any(), Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.any()))
                .thenReturn(blockedBy(
                        "com/example/artifact.jar",
                        new FirewallRuleViolation(
                                FirewallRuleType.CVSS_THRESHOLD,
                                FirewallAction.BLOCK,
                                "CVSS 10 is at or above the configured threshold of 9",
                                java.util.List.of("CVE-2021-44228", "GHSA-jfh8-c2jp-5v3q"))));

        router.handleGet("my-repo", request, response);

        verify(response).setStatus(403);
        assertEquals(0, outputBuffer.size(), "a blocked download must deliver no bytes");

        String body = bodyWriter.toString();
        assertTrue(body.contains("blocked"), body);
        assertTrue(body.contains("CVSS_THRESHOLD"), body);
        assertTrue(body.contains("CVE-2021-44228"), body);
        assertTrue(body.contains("GHSA-jfh8-c2jp-5v3q"), body);
        assertTrue(body.contains("my-repo"), body);
        verify(firewallDownloadObserver, never())
                .observeDownload(Mockito.any(), Mockito.anyString(), Mockito.anyString(), Mockito.any());
    }

    /**
     * Enforcement that took a decision has already looked the component up and
     * recorded a richer row; running the observation hook as well would double
     * every violation for an enforcing repository.
     */
    @Test
    void handleGet_firewallEnforcementAllowed_observationHookDoesNotRunTwice() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var outputBuffer = new ByteArrayOutputStream();
        givenServedArtifact(repo, data, outputBuffer);
        when(firewallEnforcementService.evaluate(
                        Mockito.any(), Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.any()))
                .thenReturn(new FirewallEvaluation(
                        repo.id(), "my-repo", "com/example/artifact.jar",
                        new FirewallRepositorySettings(
                                FirewallMode.QUARANTINE, FirewallFailMode.FAIL_OPEN, null, true),
                        null, java.util.List.of(), FirewallEvaluation.Outcome.CLEAN,
                        false, FirewallDecision.allowed()));

        router.handleGet("my-repo", request, response);

        verify(response).setStatus(200);
        assertArrayEquals(data, outputBuffer.toByteArray());
        verify(firewallDownloadObserver, never())
                .observeDownload(Mockito.any(), Mockito.anyString(), Mockito.anyString(), Mockito.any());
    }

    /**
     * A firewall that throws outright is a firewall problem, never the client's.
     * Unlike the observation hook this one runs <em>before</em> the response, so
     * "the bytes were already out" is not the reason it holds — the router
     * catching and serving is.
     */
    @Test
    void handleGet_firewallEnforcementThrows_downloadIsStillServed() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var outputBuffer = new ByteArrayOutputStream();
        givenServedArtifact(repo, data, outputBuffer);
        when(firewallEnforcementService.evaluate(
                        Mockito.any(), Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.any()))
                .thenThrow(new RuntimeException("firewall is broken"));

        assertDoesNotThrow(() -> router.handleGet("my-repo", request, response));

        verify(response).setStatus(200);
        assertArrayEquals(data, outputBuffer.toByteArray());
    }

    private static FirewallEvaluation notEnforcing(String path) {
        return new FirewallEvaluation(
                UUID.randomUUID(), "my-repo", path,
                FirewallRepositorySettings.fallback(FirewallMode.OFF),
                null, java.util.List.of(), FirewallEvaluation.Outcome.NOT_ENFORCING);
    }

    private static FirewallEvaluation blockedBy(String path, FirewallRuleViolation violation) {
        return new FirewallEvaluation(
                UUID.randomUUID(), "my-repo", path,
                new FirewallRepositorySettings(
                        FirewallMode.QUARANTINE, FirewallFailMode.FAIL_OPEN, null, true),
                null, java.util.List.of(), FirewallEvaluation.Outcome.MATCHED, false,
                FirewallDecision.blocked(UUID.randomUUID(), "Default", java.util.List.of(violation)));
    }

    private void givenServedArtifact(RepositoryConfig repo, byte[] data, ByteArrayOutputStream sink)
            throws IOException {
        givenRequestedArtifact(repo, data);
        when(response.getOutputStream()).thenReturn(new TestServletOutputStream(sink));
    }

    /**
     * Everything up to the point where the router decides what to do with the
     * content — without stubbing the output stream, which a blocked download
     * never reaches for.
     */
    private void givenRequestedArtifact(RepositoryConfig repo, byte[] data) {
        var contentResponse = new FormatResponse.ContentResponse(
                new ByteArrayInputStream(data),
                "application/java-archive",
                data.length,
                Map.of(),
                Map.of());
        when(request.getRequestURI()).thenReturn("/repository/my-repo/com/example/artifact.jar");
        when(request.getMethod()).thenReturn("GET");
        when(repositoryConfigService.getRepository(repo.name())).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("com/example/artifact.jar"), eq(request)))
                .thenReturn(contentResponse);
    }

    @Test
    void handleGet_head_noBody() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        var contentResponse = new FormatResponse.ContentResponse(
                new ByteArrayInputStream(data),
                "application/java-archive",
                data.length,
                Map.of(),
                Map.of("sha1", "abc123"));

        when(request.getRequestURI()).thenReturn("/repository/my-repo/artifact.jar");
        when(request.getMethod()).thenReturn("HEAD");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("artifact.jar"), eq(request)))
                .thenReturn(contentResponse);

        router.handleGet("my-repo", request, response);

        verify(response).setStatus(200);
        verify(response).setContentType("application/java-archive");
        // Should NOT call getOutputStream for HEAD
        verify(response, never()).getOutputStream();
    }

    /**
     * Gradle asks with HEAD whether an artifact changed. The handler has opened the blob by
     * then, and nobody reads it: without closing it, every such request leaked a file
     * descriptor, or a connection to S3.
     */
    @Test
    void handleHead_closesTheContentItDoesNotWrite() throws IOException {
        InputStream content = givenArtifactInHostedRepository();
        when(request.getMethod()).thenReturn("HEAD");

        router.handleGet("my-repo", request, response);

        verify(content).close();
    }

    /** Every check for a new version counted as a download of the whole file. */
    @Test
    void handleHead_isNoDownload() throws IOException {
        givenArtifactInHostedRepository();
        when(request.getMethod()).thenReturn("HEAD");

        router.handleGet("my-repo", request, response);

        verify(auditService).logHead(any(), eq("my-repo"), eq("artifact.jar"), eq("maven2"), any(), Mockito.anyLong());
        verify(auditService, never()).logDownload(any(), any(), any(), any(), Mockito.anyLong(), any(), Mockito.anyLong());
        verify(activityBroadcaster, never()).broadcast(any());
    }

    @Test
    void handleGet_closesTheContent_whenItFailsBeforeWriting() throws IOException {
        InputStream content = givenArtifactInHostedRepository();
        when(nvdFirewallService.checkDownload(any(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("database is gone"));

        assertThrows(IllegalStateException.class, () -> router.handleGet("my-repo", request, response));

        verify(content).close();
    }

    private InputStream givenArtifactInHostedRepository() {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        InputStream content = Mockito.mock(InputStream.class);
        when(request.getRequestURI()).thenReturn("/repository/my-repo/artifact.jar");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("artifact.jar"), eq(request)))
                .thenReturn(new FormatResponse.ContentResponse(content, "application/java-archive", 5000, Map.of(), Map.of()));
        return content;
    }

    @Test
    void handlePut_nonHosted_rejected() throws IOException {
        setAuthenticated();
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "proxy-repo", "maven2", RepositoryType.PROXY, true, "default", Map.of());
        when(repositoryConfigService.getRepository("proxy-repo")).thenReturn(Optional.of(repo));

        assertRefusedAfterReading("proxy-repo", 400, "Nothing can be uploaded to 'proxy-repo': it is a proxy repository");
    }

    @Test
    void handlePut_refusedByTheFormat_readsWhatIsLeft() throws IOException {
        givenHostedRepositoryThatRefuses();

        assertRefusedAfterReading("releases", 409, "it is there already");
    }

    @Test
    void handlePut_internalError_doesNotTellTheClientWhatWentWrongInside() throws IOException {
        givenHostedRepositoryThatAnswers(new FormatResponse.ErrorResponse(500, "/data/blobs: no space left"));
        var answer = new MockHttpServletResponse();

        router.handlePut("releases", new MockHttpServletRequest("PUT", "/repository/releases/a.jar"), answer);

        assertEquals(500, answer.getStatus());
        assertEquals("", answer.getContentAsString()); // The error page of the application has no reason in it.
    }

    /** {@code RefusedUploadValve} then closes the connection. */
    @Test
    void handlePut_refused_doesNotKeepTheConnectionOfAClientThatStopsSending() throws IOException {
        givenHostedRepositoryThatRefuses();
        var upload = new MockHttpServletRequest("PUT", "/repository/releases/a.jar") {
            @Override
            public ServletInputStream getInputStream() {
                return new DelegatingServletInputStream(new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new SocketTimeoutException();
                    }
                });
            }
        };
        var answer = new MockHttpServletResponse();

        router.handlePut("releases", upload, answer);

        assertEquals(409, answer.getStatus());
        assertEquals("close", answer.getHeader("Connection"));
        assertTrue(RefusedUpload.isStillSending(upload));
    }

    private void givenHostedRepositoryThatRefuses() throws IOException {
        givenHostedRepositoryThatAnswers(new FormatResponse.ErrorResponse(409, "it is there already"));
    }

    private void givenHostedRepositoryThatAnswers(FormatResponse refusal) throws IOException {
        setAuthenticated();
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "releases", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        when(repositoryConfigService.getRepository("releases")).thenReturn(Optional.of(repo));
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedPut(any(), anyString(), any()))
                .thenReturn(refusal);
    }

    private void assertRefusedAfterReading(String repository, int status, String reason) throws IOException {
        var upload = new MockHttpServletRequest("PUT", "/repository/" + repository + "/a.jar");
        upload.setContent(new byte[100_000]);
        var answer = new MockHttpServletResponse();

        router.handlePut(repository, upload, answer);

        assertEquals(status, answer.getStatus());
        assertEquals("application/problem+json", answer.getContentType());
        assertTrue(answer.getContentAsString().contains("\"detail\":\"" + reason + "\""), answer.getContentAsString());
        assertEquals(-1, upload.getInputStream().read());
        assertNull(answer.getHeader("Connection"));
    }

    @Test
    void handleDelete_nonHosted_rejected() throws IOException {
        setAuthenticated();
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "group-repo", "maven2", RepositoryType.GROUP, true, "default", Map.of());
        when(request.getRequestURI()).thenReturn("/repository/group-repo/some/path");
        when(repositoryConfigService.getRepository("group-repo")).thenReturn(Optional.of(repo));

        router.handleDelete("group-repo", request, response);

        verify(response).sendError(eq(400), anyString());
    }

    @Test
    void handleGet_notFoundResponse() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        var notFound = new FormatResponse.NotFoundResponse("Asset not found");

        when(request.getRequestURI()).thenReturn("/repository/my-repo/missing/path");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("missing/path"), eq(request)))
                .thenReturn(notFound);

        router.handleGet("my-repo", request, response);

        verify(response).sendError(eq(404), eq("Asset not found"));
    }

    @Test
    void handleGet_redirectResponse() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.PROXY, true, "default", Map.of());
        var redirect = new FormatResponse.RedirectResponse("https://repo1.maven.org/maven2/some/path");

        when(request.getRequestURI()).thenReturn("/repository/my-repo/some/path");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleProxyGet(eq(repo), eq("some/path"), eq(request)))
                .thenReturn(redirect);

        router.handleGet("my-repo", request, response);

        verify(response).sendRedirect("https://repo1.maven.org/maven2/some/path");
    }

    @Test
    void handleGet_createdResponse() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "my-repo", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        var created = new FormatResponse.CreatedResponse(
                "/repository/my-repo/new/path", Map.of("X-Custom", "value"));

        when(request.getRequestURI()).thenReturn("/repository/my-repo/new/path");
        when(repositoryConfigService.getRepository("my-repo")).thenReturn(Optional.of(repo));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedGet(eq(repo), eq("new/path"), eq(request)))
                .thenReturn(created);

        router.handleGet("my-repo", request, response);

        verify(response).setStatus(201);
        verify(response).setHeader("Location", "/repository/my-repo/new/path");
        verify(response).setHeader("X-Custom", "value");
    }

    @Test
    void handleGet_groupRepo_delegatesToGroupHandler() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "group-repo", "maven2", RepositoryType.GROUP, true, "default", Map.of());
        var notFound = new FormatResponse.NotFoundResponse("Not found in group");

        when(request.getRequestURI()).thenReturn("/repository/group-repo/some/path");
        when(repositoryConfigService.getRepository("group-repo")).thenReturn(Optional.of(repo));
        when(groupHandler.handleGet(eq(repo), eq("some/path"), eq(request)))
                .thenReturn(new GroupHandler.GroupResponse(notFound, null));

        router.handleGet("group-repo", request, response);

        verify(groupHandler).handleGet(repo, "some/path", request);
    }

    /**
     * The bug this branch fixes: a download served through a group used to be
     * checked against the <em>group's</em> id, which owns no assets and no
     * firewall configuration, so the firewall found nothing and served
     * everything (osTicket #155155).
     *
     * <p>Asserted at the router rather than only end-to-end because this is the
     * seam: the group resolves to a member, and the two firewall hooks have to
     * follow that indirection. A regression here is invisible in every
     * format-level test.
     */
    @Test
    void handleGet_groupRepo_firewallJudgesTheResolvingMember() throws IOException {
        var group = new RepositoryConfig(
                UUID.randomUUID(), "group-repo", "maven2", RepositoryType.GROUP, true, "default", Map.of());
        var member = new RepositoryConfig(
                UUID.randomUUID(), "maven-central", "maven2", RepositoryType.PROXY, true, "default", Map.of());
        byte[] data = "jar".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var content = new FormatResponse.ContentResponse(
                new java.io.ByteArrayInputStream(data), "application/java-archive", data.length,
                Map.of(), Map.of());

        when(request.getRequestURI()).thenReturn("/repository/group-repo/some/path");
        when(request.getMethod()).thenReturn("GET");
        when(response.getOutputStream()).thenReturn(new TestServletOutputStream(new ByteArrayOutputStream()));
        when(repositoryConfigService.getRepository("group-repo")).thenReturn(Optional.of(group));
        when(groupHandler.handleGet(eq(group), eq("some/path"), eq(request)))
                .thenReturn(new GroupHandler.GroupResponse(content, member));

        router.handleGet("group-repo", request, response);

        // Enforcement asked about the member, never about the group.
        verify(firewallEnforcementService).evaluate(
                eq(member.id()), eq("maven-central"), eq(RepositoryType.PROXY), eq("some/path"), any());
        verify(firewallEnforcementService, never()).evaluate(
                eq(group.id()), any(), any(), any(), any());

        // And so did the observation path, with the group recorded as the route.
        var context = ArgumentCaptor.forClass(FirewallRequestContext.class);
        verify(firewallDownloadObserver).observeDownload(
                eq(member.id()), eq("maven-central"), eq("some/path"), context.capture());
        assertEquals("group-repo", context.getValue().viaRepository());

        // The legacy NVD firewall shares the hook and had the same blind spot.
        verify(nvdFirewallService).checkDownload(
                eq(member.id()), eq("some/path"), eq("maven-central"), any());
    }

    /**
     * The firewalls find the component by the path. If the handler alone knows that {@code Some/PATH}
     * is {@code some/path}, it serves a file they have never heard of.
     */
    @Test
    void handleGet_severalPathsForOneFile_everybodySeesTheOneItIsStoredUnder() throws IOException {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "nuget", "nuget", RepositoryType.HOSTED, true, "default", Map.of());
        FormatRequestHandler handler = Mockito.mock(
                FormatRequestHandler.class, Mockito.withSettings().extraInterfaces(CanonicalPaths.class));
        when(((CanonicalPaths) handler).canonicalPath("Some/PATH")).thenReturn("some/path");
        when(formatRegistry.getPlugin("nuget")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(handler);
        when(request.getRequestURI()).thenReturn("/repository/nuget/Some/PATH");
        when(request.getMethod()).thenReturn("GET");
        when(response.getOutputStream()).thenReturn(new TestServletOutputStream(new ByteArrayOutputStream()));
        when(repositoryConfigService.getRepository("nuget")).thenReturn(Optional.of(repo));
        when(handler.handleHostedGet(repo, "some/path", request)).thenReturn(new FormatResponse.ContentResponse(
                new java.io.ByteArrayInputStream(new byte[1]), "application/zip", 1, Map.of(), Map.of()));

        router.handleGet("nuget", request, response);

        verify(firewallEnforcementService).evaluate(eq(repo.id()), any(), any(), eq("some/path"), any());
        verify(nvdFirewallService).checkDownload(eq(repo.id()), eq("some/path"), any(), any());
        verify(firewallDownloadObserver).observeDownload(eq(repo.id()), any(), eq("some/path"), any());
    }

    @Test
    void pathTraversal_dotDotSegment_isDetected() {
        assertTrue(RepositoryRouter.containsPathTraversal("../etc/passwd"));
        assertTrue(RepositoryRouter.containsPathTraversal("foo/../bar"));
        assertTrue(RepositoryRouter.containsPathTraversal("foo/.."));
        assertTrue(RepositoryRouter.containsPathTraversal(".."));
    }

    @Test
    void pathTraversal_normalPaths_areAllowed() {
        assertFalse(RepositoryRouter.containsPathTraversal("com/example/artifact-1.0.jar"));
        assertFalse(RepositoryRouter.containsPathTraversal("org/apache/commons/commons-lang3/3.12.0/commons-lang3-3.12.0.pom"));
        assertFalse(RepositoryRouter.containsPathTraversal("@scope/package/-/package-1.0.0.tgz"));
        assertFalse(RepositoryRouter.containsPathTraversal(""));
        assertFalse(RepositoryRouter.containsPathTraversal(null));
        // "..." is not ".." and is a valid filename
        assertFalse(RepositoryRouter.containsPathTraversal("foo/.../bar"));
    }

    @Test
    void handleGet_pathTraversal_returns400() throws IOException {
        when(request.getRequestURI()).thenReturn("/repository/my-repo/../../../etc/passwd");

        router.handleGet("my-repo", request, response);

        verify(response).sendError(eq(400), anyString());
    }

    @Test
    void handlePut_pathTraversal_returns400() throws IOException {
        setAuthenticated();
        var answer = new MockHttpServletResponse();

        router.handlePut("my-repo", new MockHttpServletRequest("PUT", "/repository/my-repo/../../etc/shadow"), answer);

        assertEquals(400, answer.getStatus());
    }

    @Test
    void handleDelete_pathTraversal_returns400() throws IOException {
        setAuthenticated();
        when(request.getRequestURI()).thenReturn("/repository/my-repo/foo/../../../etc/hosts");

        router.handleDelete("my-repo", request, response);

        verify(response).sendError(eq(400), anyString());
    }

    /**
     * A strong ETag stops the servlet container from compressing a response, because
     * compression would break the byte-for-byte promise a strong validator makes. Text
     * metadata is exactly what benefits most from compression, so it must get a weak
     * validator instead — otherwise npm packuments go out uncompressed (GitHub #1).
     */
    @Test
    void compressibleContentTypes_areRecognised() {
        assertTrue(RepositoryRouter.isCompressibleContentType("application/json"));
        assertTrue(RepositoryRouter.isCompressibleContentType("application/json;charset=utf-8"));
        assertTrue(RepositoryRouter.isCompressibleContentType("APPLICATION/JSON"));
        assertTrue(RepositoryRouter.isCompressibleContentType("text/html"));
        assertTrue(RepositoryRouter.isCompressibleContentType("application/xml"));
        assertTrue(RepositoryRouter.isCompressibleContentType("application/vnd.npm.install-v1+json"));
    }

    @Test
    void binaryContentTypes_areNotCompressible() {
        assertFalse(RepositoryRouter.isCompressibleContentType("application/octet-stream"));
        assertFalse(RepositoryRouter.isCompressibleContentType("application/gzip"));
        assertFalse(RepositoryRouter.isCompressibleContentType("image/png"));
        assertFalse(RepositoryRouter.isCompressibleContentType(null));
    }

    private static class TestServletOutputStream extends ServletOutputStream {
        private final ByteArrayOutputStream delegate;

        TestServletOutputStream(ByteArrayOutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public void write(int b) throws IOException {
            delegate.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            delegate.write(b, off, len);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {}
    }
}
