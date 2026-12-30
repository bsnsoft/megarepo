package de.bsnsoft.megarepo.repository.group;

import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.HostedPaths;
import de.bsnsoft.megarepo.repository.assets.WritePolicyGuard;
import de.bsnsoft.megarepo.repository.proxy.UpstreamPatience;
import jakarta.servlet.http.HttpServletRequest;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupHandlerTest {

    @Mock
    private GroupMemberResolver groupMemberResolver;

    @Mock
    private RoutingRules routingRules;

    @Mock
    private CallerPermissions caller;

    @Mock
    private FormatRegistry formatRegistry;

    @Mock
    private FormatPlugin formatPlugin;

    @Mock
    private FormatRequestHandler formatRequestHandler;

    @Mock
    private HttpServletRequest request;

    private GroupHandler groupHandler;

    private RepositoryConfig groupRepo;
    private RepositoryConfig hostedMember1;
    private RepositoryConfig hostedMember2;
    private RepositoryConfig proxyMember;

    @BeforeEach
    void setUp() {
        lenient().when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        lenient().when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        lenient().when(formatRequestHandler.refusal(any(), any())).thenAnswer(call -> call.getArgument(1));
        lenient().when(caller.mayKnow(any())).thenReturn(true);
        groupHandler = new GroupHandler(groupMemberResolver, formatRegistry, routingRules, caller,
                new HostedPaths(mock(AssetJpaRepository.class)), Duration.ofSeconds(10));
        groupRepo = new RepositoryConfig(
                UUID.randomUUID(), "my-group", "maven2", RepositoryType.GROUP, true, "default", Map.of());
        hostedMember1 = new RepositoryConfig(
                UUID.randomUUID(), "hosted-1", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        hostedMember2 = new RepositoryConfig(
                UUID.randomUUID(), "hosted-2", "maven2", RepositoryType.HOSTED, true, "default", Map.of());
        proxyMember = new RepositoryConfig(
                UUID.randomUUID(), "proxy-central", "maven2", RepositoryType.PROXY, true, "default", Map.of());
    }

    @Test
    void handleGet_artifact_returnsFirstMatch() {
        byte[] data = "jar content".getBytes(StandardCharsets.UTF_8);
        var content = new ContentResponse(
                new ByteArrayInputStream(data), "application/java-archive", data.length, Map.of(), Map.of());

        when(groupMemberResolver.resolveMembers(groupRepo))
                .thenReturn(List.of(hostedMember1, hostedMember2));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.isMetadataPath("com/example/lib.jar")).thenReturn(false);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember1), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(content);

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/lib.jar", request);

        assertInstanceOf(ContentResponse.class, result.response());
        // The firewall is evaluated against whoever this names, so a group that
        // reported the wrong member — or none — would judge the wrong repository's
        // policy, or no policy at all (osTicket #155155).
        assertEquals(hostedMember1, result.servedBy());
        // Should not have queried member2 because member1 returned a hit
        verify(formatRequestHandler, never()).handleHostedGet(eq(hostedMember2), any(), any());
    }

    @Test
    void handleGet_artifact_skipsMember404_returnsFromLaterMember() {
        byte[] data = "jar content".getBytes(StandardCharsets.UTF_8);
        var notFound = new NotFoundResponse("Not found");
        var content = new ContentResponse(
                new ByteArrayInputStream(data), "application/java-archive", data.length, Map.of(), Map.of());

        when(groupMemberResolver.resolveMembers(groupRepo))
                .thenReturn(List.of(hostedMember1, proxyMember));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.isMetadataPath("com/example/lib.jar")).thenReturn(false);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember1), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(notFound);
        when(formatRequestHandler.handleProxyGet(eq(proxyMember), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(content);

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/lib.jar", request);

        assertInstanceOf(ContentResponse.class, result.response());
        // The member that actually had it, not the first one tried.
        assertEquals(proxyMember, result.servedBy());
    }

    /**
     * The first time an upstream does not have a file, the proxy says so with an ErrorResponse. That
     * counted as an answer, so with a proxy before it, a hosted artifact was missing at the first
     * request for it and there at the second.
     */
    @Test
    void handleGet_artifact_skipsA404OfTheUpstream() {
        byte[] data = "jar content".getBytes(StandardCharsets.UTF_8);
        var content = new ContentResponse(
                new ByteArrayInputStream(data), "application/java-archive", data.length, Map.of(), Map.of());

        when(groupMemberResolver.resolveMembers(groupRepo)).thenReturn(List.of(proxyMember, hostedMember1));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.isMetadataPath("com/example/lib.jar")).thenReturn(false);
        when(formatRequestHandler.handleProxyGet(eq(proxyMember), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(new ErrorResponse(404, "Not found on upstream: com/example/lib.jar"));
        when(formatRequestHandler.handleHostedGet(eq(hostedMember1), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(content);

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/lib.jar", request);

        assertInstanceOf(ContentResponse.class, result.response());
        assertEquals(hostedMember1, result.servedBy());
    }

    @Test
    void handleGet_artifact_allMembers404_returnsNotFound() {
        var notFound1 = new NotFoundResponse("Not found in hosted-1");
        var notFound2 = new NotFoundResponse("Not found in hosted-2");

        when(groupMemberResolver.resolveMembers(groupRepo))
                .thenReturn(List.of(hostedMember1, hostedMember2));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.isMetadataPath("com/example/lib.jar")).thenReturn(false);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember1), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(notFound1);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember2), eq("com/example/lib.jar"), eq(request)))
                .thenReturn(notFound2);

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/lib.jar", request);

        assertInstanceOf(NotFoundResponse.class, result.response());
    }

    @Test
    void handleGet_metadata_mergesFromAllMembers() {
        byte[] merged = "<metadata>merged</metadata>".getBytes(StandardCharsets.UTF_8);
        var mergedResponse = new ContentResponse(
                new ByteArrayInputStream(merged), "application/xml", merged.length, Map.of(), Map.of());

        var content1 = new ContentResponse(
                new ByteArrayInputStream("m1".getBytes()), "application/xml", 2, Map.of(), Map.of());
        var content2 = new ContentResponse(
                new ByteArrayInputStream("m2".getBytes()), "application/xml", 2, Map.of(), Map.of());

        when(groupMemberResolver.resolveMembers(groupRepo))
                .thenReturn(List.of(hostedMember1, hostedMember2));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.isMetadataPath("com/example/maven-metadata.xml")).thenReturn(true);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember1), eq("com/example/maven-metadata.xml"), eq(request)))
                .thenReturn(content1);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember2), eq("com/example/maven-metadata.xml"), eq(request)))
                .thenReturn(content2);
        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq("com/example/maven-metadata.xml"), any()))
                .thenReturn(Optional.of(mergedResponse));

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/maven-metadata.xml", request);

        assertInstanceOf(ContentResponse.class, result.response());
        // Merged metadata belongs to no single member, and naming one would
        // attribute a firewall verdict to a repository that supplied half the
        // answer. Metadata carries no component, so there is nothing to judge.
        assertNull(result.servedBy());
        // Verify both members were queried (metadata fetches from ALL)
        verify(formatRequestHandler).handleHostedGet(eq(hostedMember1), eq("com/example/maven-metadata.xml"), eq(request));
        verify(formatRequestHandler).handleHostedGet(eq(hostedMember2), eq("com/example/maven-metadata.xml"), eq(request));
        verify(formatRequestHandler).mergeMetadata(eq(groupRepo), eq("com/example/maven-metadata.xml"), any());
    }

    @Test
    void handleGet_metadata_mergeFails_returnsFallback() {
        var notFound = new NotFoundResponse("Not found");
        byte[] data = "raw metadata".getBytes(StandardCharsets.UTF_8);
        var content = new ContentResponse(
                new ByteArrayInputStream(data), "application/xml", data.length, Map.of(), Map.of());

        when(groupMemberResolver.resolveMembers(groupRepo))
                .thenReturn(List.of(hostedMember1, hostedMember2));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.isMetadataPath("com/example/maven-metadata.xml")).thenReturn(true);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember1), eq("com/example/maven-metadata.xml"), eq(request)))
                .thenReturn(notFound);
        when(formatRequestHandler.handleHostedGet(eq(hostedMember2), eq("com/example/maven-metadata.xml"), eq(request)))
                .thenReturn(content);
        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq("com/example/maven-metadata.xml"), any()))
                .thenReturn(Optional.empty());

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/maven-metadata.xml", request);

        // Falls back to first non-404 response
        assertInstanceOf(ContentResponse.class, result.response());
    }

    // ── Members that cannot answer ──────────────────────────────────────────

    private static final String JAR = "com/example/lib.jar";
    private static final String METADATA = "com/example/maven-metadata.xml";

    @ParameterizedTest(name = "{0}")
    @MethodSource("answersOfAFailingProxy")
    void handleGet_artifact_searchesOnWhenAProxyFails(FormatResponse failure) {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.handleProxyGet(proxyMember, JAR, request)).thenReturn(failure);
        var content = content("internal");
        when(formatRequestHandler.handleHostedGet(hostedMember1, JAR, request)).thenReturn(content);

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, JAR, request);

        assertSame(content, result.response());
        assertEquals(hostedMember1, result.servedBy());
    }

    static Stream<FormatResponse> answersOfAFailingProxy() {
        return Stream.of(
                new NotFoundResponse("not found on upstream"),
                new ErrorResponse(404, "not found on upstream"),
                new ErrorResponse(502, "upstream timeout"),
                new FormatResponse.ErrorResponseWithHeaders(
                        503, "still being fetched", Map.of("Retry-After", "30"), null));
    }

    @Test
    void handleGet_artifact_searchesOnWhenAProxyThrows() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.handleProxyGet(proxyMember, JAR, request))
                .thenThrow(new IllegalStateException("blob store is full"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, JAR, request)).thenReturn(content("internal"));

        assertInstanceOf(ContentResponse.class, groupHandler.handleGet(groupRepo, JAR, request).response());
    }

    @Test
    void handleGet_artifact_nobodyHasIt_butAProxyFailed_returns502() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.handleProxyGet(proxyMember, JAR, request))
                .thenReturn(new ErrorResponse(502, "upstream timeout"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, JAR, request))
                .thenReturn(new NotFoundResponse("not here"));

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, JAR, request);

        var error = assertInstanceOf(ErrorResponseWithHeaders.class, result.response());
        assertEquals(502, error.statusCode());
        assertTrue(error.message().contains("proxy-central"), error.message());
        assertNull(result.servedBy());
    }

    /** The blacklist of a proxy is a decision, not a failure. Going on would be the bypass it must not be. */
    @Test
    void handleGet_artifact_blockedByAMember_endsTheSearch() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.handleProxyGet(proxyMember, JAR, request))
                .thenReturn(new ErrorResponse(403, "Artifact is blacklisted"));

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, JAR, request);

        assertEquals(403, assertInstanceOf(ErrorResponse.class, result.response()).statusCode());
        verify(formatRequestHandler, never()).handleHostedGet(any(), any(), any());
    }

    /** A hosted member that fails has the artifact. A public registry must not step in for it. */
    @Test
    void handleGet_artifact_failingHostedMember_isNotReplacedByAProxy() {
        givenMembers(hostedMember1, proxyMember);
        when(formatRequestHandler.handleHostedGet(hostedMember1, JAR, request))
                .thenThrow(new IllegalStateException("blob store unreachable"));

        assertThrows(IllegalStateException.class, () -> groupHandler.handleGet(groupRepo, JAR, request));

        verify(formatRequestHandler, never()).handleProxyGet(any(), any(), any());
    }

    @Test
    void handleGet_mergedMetadata_withAFailedMember_isMarkedIncomplete() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.isMetadataPath(METADATA)).thenReturn(true);
        when(formatRequestHandler.handleProxyGet(proxyMember, METADATA, request))
                .thenReturn(new ErrorResponse(502, "upstream timeout"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, METADATA, request)).thenReturn(content("internal"));
        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq(METADATA), any()))
                .thenReturn(Optional.of(content("merged")));

        var result = assertInstanceOf(ContentResponse.class,
                groupHandler.handleGet(groupRepo, METADATA, request).response());

        assertEquals("no-store", result.headers().get("Cache-Control"));
        assertEquals("proxy-central", result.headers().get("X-MegaRepo-Incomplete"));
    }

    @Test
    void handleGet_mergedMetadata_complete_carriesNoMark() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.isMetadataPath(METADATA)).thenReturn(true);
        when(formatRequestHandler.handleProxyGet(proxyMember, METADATA, request))
                .thenReturn(new NotFoundResponse("not on upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, METADATA, request)).thenReturn(content("internal"));
        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq(METADATA), any()))
                .thenReturn(Optional.of(content("merged")));

        var result = assertInstanceOf(ContentResponse.class,
                groupHandler.handleGet(groupRepo, METADATA, request).response());

        assertTrue(result.headers().isEmpty());
    }

    @Test
    void handleGet_metadataAndItsChecksum_nobodyHasIt_butAProxyFailed_return502() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.isMetadataPath(METADATA)).thenReturn(true);
        when(formatRequestHandler.handleProxyGet(proxyMember, METADATA, request))
                .thenReturn(new ErrorResponse(502, "upstream timeout"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, METADATA, request))
                .thenReturn(new NotFoundResponse("not here"));

        assertEquals(502, assertInstanceOf(ErrorResponseWithHeaders.class,
                groupHandler.handleGet(groupRepo, METADATA, request).response()).statusCode());
        assertEquals(502, assertInstanceOf(ErrorResponseWithHeaders.class,
                groupHandler.handleGet(groupRepo, METADATA + ".sha1", request).response()).statusCode());
    }

    @Test
    void handleGet_firstHitMetadata_doesNotAskTheMembersBehindTheHit() {
        givenMembers(hostedMember1, proxyMember);
        when(formatRequestHandler.isMetadataPath("internal-lib")).thenReturn(true);
        when(formatRequestHandler.isFirstHitMetadata("internal-lib")).thenReturn(true);
        when(formatRequestHandler.handleHostedGet(hostedMember1, "internal-lib", request))
                .thenReturn(content("packument"));

        var result = assertInstanceOf(ContentResponse.class,
                groupHandler.handleGet(groupRepo, "internal-lib", request).response());

        assertTrue(result.headers().isEmpty());
        verify(formatRequestHandler, never()).handleProxyGet(any(), any(), any());
    }

    @Test
    void handleGet_firstHitMetadata_afterAFailedMember_isMarkedIncomplete() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.isMetadataPath("lib")).thenReturn(true);
        when(formatRequestHandler.isFirstHitMetadata("lib")).thenReturn(true);
        when(formatRequestHandler.handleProxyGet(proxyMember, "lib", request))
                .thenReturn(new ErrorResponse(502, "upstream timeout"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, "lib", request)).thenReturn(content("packument"));

        var result = assertInstanceOf(ContentResponse.class,
                groupHandler.handleGet(groupRepo, "lib", request).response());

        assertEquals("proxy-central", result.headers().get("X-MegaRepo-Incomplete"));
    }

    @Test
    void handleGet_metadata_closesEveryMemberStreamItDoesNotReturn() {
        givenMembers(hostedMember1, hostedMember2);
        when(formatRequestHandler.isMetadataPath(METADATA)).thenReturn(true);
        var first = new CloseTrackingStream();
        var second = new CloseTrackingStream();
        when(formatRequestHandler.handleHostedGet(hostedMember1, METADATA, request)).thenReturn(content(first));
        when(formatRequestHandler.handleHostedGet(hostedMember2, METADATA, request)).thenReturn(content(second));
        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq(METADATA), any())).thenReturn(Optional.empty());

        groupHandler.handleGet(groupRepo, METADATA, request);

        assertFalse(first.closed, "this one is the answer; the router closes it after writing");
        assertTrue(second.closed);

        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq(METADATA), any()))
                .thenReturn(Optional.of(content("merged")));

        groupHandler.handleGet(groupRepo, METADATA, request);

        assertTrue(first.closed);
    }

    @Test
    void handleGet_artifact_slowProxy_isPassedOver() {
        givenMembers(proxyMember, hostedMember1);
        givenSlowProxy("lib.jar", content("from upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, "lib.jar", request)).thenReturn(content("internal"));

        var result = groupHandler.handleGet(groupRepo, "lib.jar", request);

        assertEquals(hostedMember1, result.servedBy());
        verify(formatRequestHandler, times(1)).handleProxyGet(proxyMember, "lib.jar", request);
    }

    @Test
    void handleGet_artifact_slowProxy_getsAllTheTimeItNeeds_ifNobodyElseHasIt() {
        givenMembers(proxyMember, hostedMember1);
        givenSlowProxy("lib.jar", content("from upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, "lib.jar", request))
                .thenReturn(new NotFoundResponse("no"));

        var result = groupHandler.handleGet(groupRepo, "lib.jar", request);

        assertInstanceOf(ContentResponse.class, result.response());
        assertEquals(proxyMember, result.servedBy());
    }

    /** With the hosted repositories first, as recommended, a slow upstream is asked once and in full. */
    @Test
    void handleGet_artifact_lastMember_isNotHurried() {
        givenMembers(hostedMember1, proxyMember);
        givenSlowProxy("lib.jar", content("from upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, "lib.jar", request))
                .thenReturn(new NotFoundResponse("no"));

        assertInstanceOf(ContentResponse.class, groupHandler.handleGet(groupRepo, "lib.jar", request).response());

        verify(formatRequestHandler, times(1)).handleProxyGet(proxyMember, "lib.jar", request);
    }

    @Test
    void handleGet_firstHitMetadata_fromASlowProxyAfterAll_isComplete() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.isMetadataPath("lodash")).thenReturn(true);
        when(formatRequestHandler.isFirstHitMetadata("lodash")).thenReturn(true);
        givenSlowProxy("lodash", content("from upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, "lodash", request))
                .thenReturn(new NotFoundResponse("no"));

        var response = assertInstanceOf(
                ContentResponse.class, groupHandler.handleGet(groupRepo, "lodash", request).response());

        assertFalse(response.headers().containsKey(GroupHandler.INCOMPLETE_HEADER));
    }

    @Test
    void handleGet_mergedMetadata_slowProxy_isLeftOut_unlessNobodyElseHasTheDocument() {
        givenMembers(proxyMember, hostedMember1);
        when(formatRequestHandler.isMetadataPath("maven-metadata.xml")).thenReturn(true);
        when(formatRequestHandler.mergeMetadata(eq(groupRepo), eq("maven-metadata.xml"), any()))
                .thenReturn(Optional.empty());
        givenSlowProxy("maven-metadata.xml", content("from upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, "maven-metadata.xml", request))
                .thenReturn(content("internal"), new NotFoundResponse("no"));

        var without = assertInstanceOf(
                ContentResponse.class, groupHandler.handleGet(groupRepo, "maven-metadata.xml", request).response());
        assertEquals("proxy-central", without.headers().get(GroupHandler.INCOMPLETE_HEADER));

        var with = assertInstanceOf(
                ContentResponse.class, groupHandler.handleGet(groupRepo, "maven-metadata.xml", request).response());
        assertFalse(with.headers().containsKey(GroupHandler.INCOMPLETE_HEADER));
    }

    /** Answers only a request that is not in a hurry. */
    private void givenSlowProxy(String path, FormatResponse answer) {
        when(formatRequestHandler.handleProxyGet(proxyMember, path, request)).thenAnswer(call -> {
            if (UpstreamPatience.limit().isEmpty()) {
                return answer;
            }
            UpstreamPatience.runOut();
            return new ErrorResponse(502, "takes long to answer");
        });
    }

    private void givenMembers(RepositoryConfig... members) {
        when(groupMemberResolver.resolveMembers(groupRepo)).thenReturn(List.of(members));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
    }

    private static ContentResponse content(String text) {
        return content(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static ContentResponse content(InputStream stream) {
        return new ContentResponse(stream, "application/xml", -1, Map.of(), Map.of());
    }

    private static final class CloseTrackingStream extends ByteArrayInputStream {
        private boolean closed;

        CloseTrackingStream() {
            super(new byte[0]);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    void handleGet_noOnlineMembers_returnsNotFound() {
        when(groupMemberResolver.resolveMembers(groupRepo))
                .thenReturn(List.of());

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, "com/example/lib.jar", request);

        assertInstanceOf(NotFoundResponse.class, result.response());
    }

    @Test
    void handleGet_artifact_passesOverAProxyWhoseRoutingRuleKeepsThePathBack() {
        String path = "com/example/lib.jar";
        when(groupMemberResolver.resolveMembers(groupRepo)).thenReturn(List.of(proxyMember, hostedMember1));
        when(routingRules.refusedBy(proxyMember, formatRequestHandler, path)).thenReturn(Optional.of("rule"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, path, request)).thenReturn(new NotFoundResponse("no"));

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, path, request);

        // Not 502: that the proxy was not asked is no failure.
        assertInstanceOf(NotFoundResponse.class, result.response());
        verify(formatRequestHandler, never()).handleProxyGet(any(), any(), any());
    }

    @Test
    void handleGet_metadataChecksum_asksTheRuleAboutTheMetadata() {
        String metadata = "com/example/maven-metadata.xml";
        when(formatRequestHandler.isMetadataPath(metadata)).thenReturn(true);
        when(groupMemberResolver.resolveMembers(groupRepo)).thenReturn(List.of(proxyMember));
        when(routingRules.refusedBy(proxyMember, formatRequestHandler, metadata)).thenReturn(Optional.of("rule"));

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, metadata + ".sha1", request);

        assertInstanceOf(NotFoundResponse.class, result.response());
        verify(formatRequestHandler, never()).handleProxyGet(any(), any(), any());
    }

    @Test
    void handlePut_delegatesToWritableMember() {
        var writableMember = hostedMember1;
        var created = new FormatResponse.CreatedResponse("/repository/hosted-1/com/lib.jar", Map.of());
        var attrs = Map.<String, Object>of("group", Map.of("writableMember", "hosted-1"));
        var groupWithWritable = new RepositoryConfig(
                groupRepo.id(), groupRepo.name(), "maven2", RepositoryType.GROUP, true, "default", attrs);

        when(groupMemberResolver.getWritableMember(groupWithWritable))
                .thenReturn(Optional.of(writableMember));
        when(formatRegistry.getPlugin("maven2")).thenReturn(formatPlugin);
        when(formatPlugin.getRequestHandler()).thenReturn(formatRequestHandler);
        when(formatRequestHandler.handleHostedPut(eq(writableMember), eq("com/lib.jar"), eq(request)))
                .thenReturn(created);

        FormatResponse result = groupHandler.handlePut(groupWithWritable, "com/lib.jar", request);

        assertInstanceOf(FormatResponse.CreatedResponse.class, result);
        verify(formatRequestHandler).handleHostedPut(writableMember, "com/lib.jar", request);
    }

    @Test
    void handlePut_noWritableMember_returns405() {
        when(groupMemberResolver.getWritableMember(groupRepo))
                .thenReturn(Optional.empty());

        FormatResponse result = groupHandler.handlePut(groupRepo, "com/lib.jar", request);

        assertInstanceOf(ErrorResponse.class, result);
        ErrorResponse error = (ErrorResponse) result;
        assertEquals(405, error.statusCode());
    }

    /** The caller gets the names they may know, and how many others there are. */
    @Test
    void handleGet_namesOnlyMembersTheCallerMayKnow() {
        var secondProxy = new RepositoryConfig(
                UUID.randomUUID(), "proxy-second", "maven2", RepositoryType.PROXY, true, "default", Map.of());
        givenMembers(proxyMember, secondProxy);
        when(formatRequestHandler.handleProxyGet(any(), eq(JAR), any())).thenReturn(new ErrorResponse(502, "down"));

        when(caller.mayKnow("proxy-central")).thenReturn(false);
        assertEquals("'%s' not found in group 'my-group', but these members could not be asked: proxy-second, 1 more"
                .formatted(JAR), message(groupHandler.handleGet(groupRepo, JAR, request).response()));

        when(caller.mayKnow("proxy-second")).thenReturn(false);
        assertEquals("'%s' not found in group 'my-group', but these members could not be asked: 2 members"
                .formatted(JAR), message(groupHandler.handleGet(groupRepo, JAR, request).response()));
    }

    @Test
    void handleGet_whatAMemberSaysHasTheNameOfTheGroup_ifTheCallerMayNotKnowIt() {
        givenMembers(proxyMember, hostedMember1);
        when(caller.mayKnow("proxy-central")).thenReturn(false);
        when(formatRequestHandler.handleProxyGet(any(), eq(JAR), any())).thenAnswer(call ->
                new ErrorResponse(403, "refused by " + call.<RepositoryConfig>getArgument(0).displayName()));

        GroupHandler.GroupResponse result = groupHandler.handleGet(groupRepo, JAR, request);

        assertEquals("refused by my-group", message(result.response()));
        assertEquals("proxy-central", result.servedBy().name(), "for the log and the firewall");
    }

    @Test
    void handlePut_whoMayNotReplaceIsToldOfThePermissionOnTheGroup() {
        when(groupMemberResolver.getWritableMember(groupRepo)).thenReturn(Optional.of(hostedMember1));
        when(request.getAttribute(any())).thenReturn(true);
        when(formatRequestHandler.handleHostedPut(any(), eq(JAR), any())).thenAnswer(call -> new ErrorResponse(403,
                WritePolicyGuard.replacingDeniedMessage(call.getArgument(0), "it is there")));

        assertEquals("Replacing what is published in 'my-group' needs the permission 'edit' (it is there)",
                message(groupHandler.handlePut(groupRepo, JAR, request)));
    }

    /** A proxy without its upstream is no reason to refuse an upload. */
    @Test
    void handleGet_beforeAnUpload_theWritableMemberDecides() {
        givenMembers(proxyMember, hostedMember1);
        givenSlowProxy(JAR, content("from upstream"));
        when(formatRequestHandler.handleHostedGet(hostedMember1, JAR, request)).thenReturn(new NotFoundResponse("no"));
        when(formatRequestHandler.asksBeforeUpload(JAR, request)).thenReturn(true);
        when(groupMemberResolver.getWritableMember(groupRepo)).thenReturn(Optional.of(hostedMember1));
        when(caller.mayPublish("my-group")).thenReturn(true);

        assertTrue(groupHandler.handleGet(groupRepo, JAR, request).response().isNotFound());
        verify(formatRequestHandler, times(1)).handleProxyGet(proxyMember, JAR, request);
    }

    @Test
    void handleGet_likeBeforeAnUpload_butItCannotBeOne() {
        givenMembers(hostedMember1, proxyMember);
        when(formatRequestHandler.handleHostedGet(hostedMember1, JAR, request)).thenReturn(new NotFoundResponse("no"));
        when(formatRequestHandler.handleProxyGet(proxyMember, JAR, request)).thenReturn(new ErrorResponse(502, "down"));
        when(formatRequestHandler.asksBeforeUpload(JAR, request)).thenReturn(true);

        when(groupMemberResolver.getWritableMember(groupRepo)).thenReturn(Optional.empty());
        assertTrue(groupHandler.handleGet(groupRepo, JAR, request).response().isServerError(), "no writable member");

        when(groupMemberResolver.getWritableMember(groupRepo)).thenReturn(Optional.of(hostedMember1));
        when(caller.mayPublish("my-group")).thenReturn(false);
        assertTrue(groupHandler.handleGet(groupRepo, JAR, request).response().isServerError(), "may only read");
    }

    private static String message(FormatResponse response) {
        return switch (response) {
            case ErrorResponse error -> error.message();
            case FormatResponse.ErrorResponseWithHeaders error -> error.message();
            default -> throw new AssertionError(response);
        };
    }
}
