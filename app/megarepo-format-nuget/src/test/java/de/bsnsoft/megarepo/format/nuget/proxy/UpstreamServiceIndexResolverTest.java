package de.bsnsoft.megarepo.format.nuget.proxy;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.format.nuget.proxy.UpstreamServiceIndexResolver.UpstreamResources;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UpstreamServiceIndexResolverTest {

    private static final String UPSTREAM_INDEX = "https://api.nuget.org/v3/index.json";

    private static final String SERVICE_INDEX_JSON = """
            {
              "version": "3.0.0",
              "resources": [
                {"@id": "https://azuresearch-usnc.nuget.org/query", "@type": "SearchQueryService"},
                {"@id": "https://api.nuget.org/v3/registration5-semver1/", "@type": "RegistrationsBaseUrl"},
                {"@id": "https://api.nuget.org/v3-flatcontainer/", "@type": "PackageBaseAddress/3.0.0"},
                {"@id": "https://api.nuget.org/v3/registration5-gz-semver2/", "@type": "RegistrationsBaseUrl/3.6.0"}
              ]
            }
            """;

    @Mock
    private RemoteHttpClient remoteHttpClient;

    private final UpstreamAvailability availability =
            new UpstreamAvailability(Duration.ofSeconds(30), new SimpleMeterRegistry());

    private RepositoryConfig proxyRepo() {
        return new RepositoryConfig(
                UUID.randomUUID(), "nuget-proxy", "nuget", RepositoryType.PROXY, true, "default",
                Map.of("proxy", Map.of("remoteUrl", UPSTREAM_INDEX)));
    }

    @Test
    void resolve_extractsResourceBasesAndPrefersSemver2Registrations() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, SERVICE_INDEX_JSON));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://api.nuget.org/v3-flatcontainer", resources.get().flatContainerBase());
        assertEquals("https://api.nuget.org/v3/registration5-gz-semver2", resources.get().registrationsBase());
        assertEquals("https://azuresearch-usnc.nuget.org/query", resources.get().searchBase());
    }

    @Test
    void resolve_cachesResultWithinTtl() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, SERVICE_INDEX_JSON));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        RepositoryConfig repo = proxyRepo();
        resolver.resolve(repo);
        resolver.resolve(repo);

        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());
    }

    @Test
    void resolve_upstreamError_returnsEmpty() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(503, ""));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        assertTrue(resolver.resolve(proxyRepo()).isEmpty());
    }

    @Test
    void resolve_missingFlatContainer_returnsEmpty() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenReturn(response(200, "{\"resources\":[]}"));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        assertTrue(resolver.resolve(proxyRepo()).isEmpty());
    }

    @Test
    void resolve_usesConfiguredUpstreamCredentials() throws IOException {
        RepositoryConfig repo = new RepositoryConfig(
                UUID.randomUUID(), "nuget-proxy", "nuget", RepositoryType.PROXY, true, "default",
                Map.of("proxy", Map.of(
                        "remoteUrl", UPSTREAM_INDEX, "username", "alice", "password", "secret")));
        when(remoteHttpClient.fetchWithAuth(eq(UPSTREAM_INDEX), eq("alice"), eq("secret"), any()))
                .thenReturn(response(200, SERVICE_INDEX_JSON));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        assertTrue(resolver.resolve(repo).isPresent());
        verify(remoteHttpClient, times(1)).fetchWithAuth(eq(UPSTREAM_INDEX), eq("alice"), eq("secret"), any());
    }

    /** Registrations and search used to go around the proxy of the repository. */
    @Test
    void requests_useTheHttpProxyOfTheRepository_andKeepItsLoginFromOtherServers() throws IOException {
        var proxy = new RemoteHttpClient.HttpProxyConfig("proxy.corp", 3128, "corp", "proxy-secret");
        RepositoryConfig repo = new RepositoryConfig(
                UUID.randomUUID(), "nuget-proxy", "nuget", RepositoryType.PROXY, true, "default",
                Map.of("proxy", Map.of(
                        "remoteUrl", UPSTREAM_INDEX, "username", "alice", "password", "secret",
                        "httpProxy", Map.of(
                                "host", "proxy.corp", "port", 3128, "username", "corp", "password", "proxy-secret"))));
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);

        resolver.fetchWithRepoAuth(repo, "https://api.nuget.org/v3/registration5-gz-semver2/a/index.json");
        resolver.fetchWithRepoAuth(repo, "https://azuresearch-usnc.nuget.org/query?q=a");

        verify(remoteHttpClient).fetchWithAuthViaProxy(
                "https://api.nuget.org/v3/registration5-gz-semver2/a/index.json", "alice", "secret", proxy, Map.of());
        verify(remoteHttpClient).fetchViaProxy("https://azuresearch-usnc.nuget.org/query?q=a", Map.of(), proxy);
    }

    @Test
    void resolve_matchesVersionedResourceTypes() throws IOException {
        // A feed that publishes only the versioned spellings — Visual Studio's
        // search failed with 502 because none of these used to match.
        String index = serviceIndex(
                resource("https://upstream.example/query", "SearchQueryService/3.5.0"),
                resource("https://upstream.example/registration/", "RegistrationsBaseUrl/3.6.0"),
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/flat", resources.get().flatContainerBase());
        assertEquals("https://upstream.example/registration", resources.get().registrationsBase());
        assertEquals("https://upstream.example/query", resources.get().searchBase());
    }

    @Test
    void resolve_matchesUnversionedResourceTypes() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/query", "SearchQueryService"),
                resource("https://upstream.example/registration/", "RegistrationsBaseUrl"),
                resource("https://upstream.example/flat/", "PackageBaseAddress"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/flat", resources.get().flatContainerBase());
        assertEquals("https://upstream.example/registration", resources.get().registrationsBase());
        assertEquals("https://upstream.example/query", resources.get().searchBase());
    }

    @Test
    void resolve_mixedVersions_picksHighestIndependentOfDocumentOrder() throws IOException {
        String[] entries = {
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                resource("https://upstream.example/query-plain", "SearchQueryService"),
                resource("https://upstream.example/query-beta", "SearchQueryService/3.0.0-beta"),
                resource("https://upstream.example/query-300", "SearchQueryService/3.0.0"),
                resource("https://upstream.example/query-350", "SearchQueryService/3.5.0"),
        };
        String[] reversed = new String[entries.length];
        for (int i = 0; i < entries.length; i++) {
            reversed[i] = entries[entries.length - 1 - i];
        }
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenReturn(response(200, serviceIndex(entries)))
                .thenReturn(response(200, serviceIndex(reversed)));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> forward = resolver.resolve(proxyRepo());
        Optional<UpstreamResources> backward = resolver.resolve(proxyRepo());

        assertTrue(forward.isPresent());
        assertTrue(backward.isPresent());
        assertEquals("https://upstream.example/query-350", forward.get().searchBase());
        assertEquals("https://upstream.example/query-350", backward.get().searchBase());
    }

    @Test
    void resolve_prefersNamedVariantOverNumericAndPlainRegistrations() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                resource("https://upstream.example/registration-semver1/", "RegistrationsBaseUrl"),
                resource("https://upstream.example/registration-360/", "RegistrationsBaseUrl/3.6.0"),
                resource("https://upstream.example/registration-versioned/", "RegistrationsBaseUrl/Versioned"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/registration-versioned",
                resources.get().registrationsBase());
    }

    @Test
    void resolve_duplicateEqualTypes_keepsFirstListedEndpoint() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                resource("https://upstream.example/query-primary", "SearchQueryService/3.5.0"),
                resource("https://upstream.example/query-secondary", "SearchQueryService/3.5.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/query-primary", resources.get().searchBase());
    }

    @Test
    void resolve_versionedFlatContainerOnly_isEnough() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/flat-old/", "PackageBaseAddress/2.0.0"),
                resource("https://upstream.example/flat-new/", "PackageBaseAddress/3.0.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/flat-new", resources.get().flatContainerBase());
        assertNull(resources.get().registrationsBase());
        assertNull(resources.get().searchBase());
        assertNull(resources.get().autocompleteBase());
    }

    @Test
    void resolve_unrelatedResourceTypesAreIgnored() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                resource("https://upstream.example/push", "PackagePublish/2.0.0"),
                resource("https://upstream.example/vulns", "VulnerabilityInfo/6.7.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/flat", resources.get().flatContainerBase());
        assertNull(resources.get().searchBase());
    }

    // ── @type as a JSON-LD array ────────────────────────────────────────

    @Test
    void resolve_matchesArrayTypeValues() throws IOException {
        // JSON-LD allows an array of types, and Artifactory / Azure DevOps style
        // feeds use it. Reading it as a string yielded "" and dropped the entry.
        String index = serviceIndex(
                arrayResource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                arrayResource("https://upstream.example/registration/",
                        "RegistrationsBaseUrl", "RegistrationsBaseUrl/3.6.0"),
                arrayResource("https://upstream.example/query",
                        "SearchQueryService", "SearchQueryService/3.0.0-beta"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/flat", resources.get().flatContainerBase());
        assertEquals("https://upstream.example/registration", resources.get().registrationsBase());
        assertEquals("https://upstream.example/query", resources.get().searchBase());
    }

    @Test
    void resolve_arrayType_oneEntryCanServeSeveralResourceTypes() throws IOException {
        String index = serviceIndex(
                arrayResource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                arrayResource("https://upstream.example/query",
                        "SearchQueryService/3.5.0", "SearchAutocompleteService/3.5.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/query", resources.get().searchBase());
        assertEquals("https://upstream.example/query", resources.get().autocompleteBase());
    }

    @Test
    void resolve_arrayAndStringTypes_shareTheSameSelectionRule() throws IOException {
        // The array form takes part in the normal grouping: the highest version
        // wins no matter which spelling carried it.
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                arrayResource("https://upstream.example/query-array", "SearchQueryService/3.0.0-beta"),
                resource("https://upstream.example/query-string", "SearchQueryService/3.5.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/query-string", resources.get().searchBase());
    }

    @Test
    void resolve_emptyOrNonTextualArrayType_skipsEntry() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                "{\"@id\":\"https://upstream.example/nothing\",\"@type\":[]}",
                "{\"@id\":\"https://upstream.example/objects\",\"@type\":[{\"x\":\"SearchQueryService\"}]}");
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/flat", resources.get().flatContainerBase());
        assertNull(resources.get().searchBase());
    }

    // ── SearchAutocompleteService ───────────────────────────────────────

    @Test
    void resolve_extractsUnversionedSearchAutocompleteService() throws IOException {
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                resource("https://upstream.example/autocomplete/", "SearchAutocompleteService"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/autocomplete", resources.get().autocompleteBase());
    }

    @Test
    void resolve_versionedSearchAutocompleteService_picksHighestVersion() throws IOException {
        // nuget.org publishes the autocomplete endpoint under several revisions.
        String index = serviceIndex(
                resource("https://upstream.example/flat/", "PackageBaseAddress/3.0.0"),
                resource("https://upstream.example/autocomplete-beta", "SearchAutocompleteService/3.0.0-beta"),
                resource("https://upstream.example/autocomplete-rc", "SearchAutocompleteService/3.0.0-rc"),
                resource("https://upstream.example/autocomplete-350", "SearchAutocompleteService/3.5.0"));
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(200, index));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability);
        Optional<UpstreamResources> resources = resolver.resolve(proxyRepo());

        assertTrue(resources.isPresent());
        assertEquals("https://upstream.example/autocomplete-350", resources.get().autocompleteBase());
    }

    // ── Negative caching / backoff ──────────────────────────────────────

    @Test
    void resolve_failedFetch_isNotRetriedWithinBackoff() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(503, ""));

        var clock = new TestClock();
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability, clock);
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isEmpty());
        assertTrue(resolver.resolve(repo).isEmpty());
        assertTrue(resolver.resolve(repo).isEmpty());

        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());
    }

    @Test
    void resolve_indexWithoutRequiredResources_isNegativelyCachedToo() throws IOException {
        // Reachable but unusable: a 200 without PackageBaseAddress is a failure
        // just like a 503, and must not be re-fetched on every request.
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenReturn(response(200, "{\"resources\":[]}"));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability, new TestClock());
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isEmpty());
        assertTrue(resolver.resolve(repo).isEmpty());

        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());
    }

    @Test
    void resolve_retriesOnceTheBackoffElapsed() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenReturn(response(503, ""))
                .thenReturn(response(200, SERVICE_INDEX_JSON));

        var clock = new TestClock();
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability, clock);
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isEmpty());
        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());

        clock.advance(Duration.ofSeconds(31)); // past the 30s first-failure backoff

        Optional<UpstreamResources> recovered = resolver.resolve(repo);
        assertTrue(recovered.isPresent());
        assertEquals("https://api.nuget.org/v3-flatcontainer", recovered.get().flatContainerBase());
        verify(remoteHttpClient, times(2)).fetch(eq(UPSTREAM_INDEX), any());
    }

    @Test
    void resolve_consecutiveFailures_widenTheBackoff() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenReturn(response(503, ""));

        var clock = new TestClock();
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability, clock);
        RepositoryConfig repo = proxyRepo();

        resolver.resolve(repo); // failure 1 → 30s
        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());

        clock.advance(Duration.ofSeconds(31));
        resolver.resolve(repo); // failure 2 → 60s
        verify(remoteHttpClient, times(2)).fetch(eq(UPSTREAM_INDEX), any());

        clock.advance(Duration.ofSeconds(31)); // still inside the widened window
        resolver.resolve(repo);
        verify(remoteHttpClient, times(2)).fetch(eq(UPSTREAM_INDEX), any());

        clock.advance(Duration.ofSeconds(31)); // 62s after failure 2 → retry allowed
        resolver.resolve(repo);
        verify(remoteHttpClient, times(3)).fetch(eq(UPSTREAM_INDEX), any());
    }

    @Test
    void resolve_duringBackoff_keepsServingStaleResources() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenReturn(response(200, SERVICE_INDEX_JSON))
                .thenReturn(response(503, ""));

        var clock = new TestClock();
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability, clock);
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isPresent());

        clock.advance(Duration.ofMinutes(6)); // past the 5 minute metadata TTL

        Optional<UpstreamResources> stale = resolver.resolve(repo); // fetch fails
        assertTrue(stale.isPresent());
        assertEquals("https://api.nuget.org/v3-flatcontainer", stale.get().flatContainerBase());

        Optional<UpstreamResources> staleAgain = resolver.resolve(repo); // inside the backoff
        assertTrue(staleAgain.isPresent());
        assertEquals("https://api.nuget.org/v3-flatcontainer", staleAgain.get().flatContainerBase());

        verify(remoteHttpClient, times(2)).fetch(eq(UPSTREAM_INDEX), any());
    }

    @Test
    void invalidate_clearsTheFailureBackoff() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenReturn(response(503, ""))
                .thenReturn(response(200, SERVICE_INDEX_JSON));

        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, availability, new TestClock());
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isEmpty());
        resolver.invalidate(repo.id());

        assertTrue(resolver.resolve(repo).isPresent());
        verify(remoteHttpClient, times(2)).fetch(eq(UPSTREAM_INDEX), any());
    }

    // ── Unreachable upstream ────────────────────────────────────────────

    /** Two memories of the same outage would add up to a longer one. */
    @Test
    void resolve_unreachableUpstream_isLeftToUpstreamAvailability() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any()))
                .thenThrow(new ConnectException("Connection refused"))
                .thenReturn(response(200, SERVICE_INDEX_JSON));
        var oneSecond = new UpstreamAvailability(Duration.ofSeconds(1), new SimpleMeterRegistry());
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, oneSecond, new TestClock());
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isEmpty());
        assertTrue(resolver.resolve(repo).isEmpty());
        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());
        assertEquals("Failed to resolve upstream NuGet service index: the upstream is unavailable, "
                + "the connection failed", resolver.describeFailure(repo));

        await(() -> oneSecond.outageOf(repo.name()).isEmpty());
        assertTrue(resolver.resolve(repo).isPresent(), "no backoff of its own on top");
    }

    @Test
    void resolve_withoutThePause_unreachableUpstreamStillBacksOff() throws IOException {
        when(remoteHttpClient.fetch(eq(UPSTREAM_INDEX), any())).thenThrow(new ConnectException("Connection refused"));
        var switchedOff = new UpstreamAvailability(Duration.ZERO, new SimpleMeterRegistry());
        var resolver = new UpstreamServiceIndexResolver(remoteHttpClient, switchedOff, new TestClock());
        RepositoryConfig repo = proxyRepo();

        assertTrue(resolver.resolve(repo).isEmpty());
        assertTrue(resolver.resolve(repo).isEmpty());

        verify(remoteHttpClient, times(1)).fetch(eq(UPSTREAM_INDEX), any());
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "did not happen in time");
            Thread.onSpinWait();
        }
    }

    // ── Fixtures ────────────────────────────────────────────────────────

    private static String serviceIndex(String... resourceEntries) {
        return "{\"version\":\"3.0.0\",\"resources\":[" + String.join(",", resourceEntries) + "]}";
    }

    private static String resource(String id, String type) {
        return "{\"@id\":\"" + id + "\",\"@type\":\"" + type + "\"}";
    }

    /** A {@code resources[]} entry whose {@code @type} is a JSON-LD array. */
    private static String arrayResource(String id, String... types) {
        String array = Stream.of(types).map(t -> "\"" + t + "\"").collect(Collectors.joining(","));
        return "{\"@id\":\"" + id + "\",\"@type\":[" + array + "]}";
    }

    private static RemoteHttpClient.RemoteResponse response(int status, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new RemoteHttpClient.RemoteResponse(
                status, new ByteArrayInputStream(bytes), bytes.length, "application/json");
    }

    /** Hand-wound clock so the TTL and the failure backoff can be stepped over without sleeping. */
    private static final class TestClock extends Clock {

        private Instant now = Instant.parse("2026-08-05T12:00:00Z");

        void advance(Duration amount) {
            now = now.plus(amount);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
