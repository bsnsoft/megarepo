package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.HostedPaths;
import de.bsnsoft.megarepo.repository.group.GroupHandler;
import de.bsnsoft.megarepo.repository.group.GroupHandler.GroupResponse;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A group of two hosted repositories and a proxy, in front of a registry on the internet that
 * is reached through a forward proxy.
 */
class DockerGroupTest extends DockerRegistryTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** What the internet has, by host and path. The status alone is an answer as well. */
    private final Map<String, Object> internet = new HashMap<>();
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private HttpServer forwardProxy;

    private final CallerPermissions caller = mock(CallerPermissions.class);
    private RepositoryConfig second;
    private RepositoryConfig hub;
    private RepositoryConfig group;
    private GroupHandler groups;

    @BeforeEach
    void createGroup() {
        when(caller.mayKnow(any())).thenReturn(true);
        when(caller.mayPublish("docker-all")).thenReturn(true);
        second = repository("docker-second", RepositoryType.HOSTED, Map.of());
        hub = repository("docker-hub", RepositoryType.PROXY, Map.of("proxy", Map.of("remoteUrl", "http://hub.example")));
        group = group(Map.of("group", Map.of("writableMember", "docker-second")), hosted, second, hub);
        var formats = new FormatRegistry();
        formats.register(new DockerFormatPlugin(registry, new DockerCoordinateExtractor()));
        groups = new GroupHandler(
                new GroupMemberResolver(repositories), formats, routingRules, caller,
                new HostedPaths(mock(AssetJpaRepository.class)), Duration.ofMillis(300));
    }

    private RepositoryConfig group(Map<String, Object> attributes, RepositoryConfig... members) {
        jdbc.update("DELETE FROM repositories WHERE name = 'docker-all'");
        RepositoryConfig created = repository("docker-all", RepositoryType.GROUP, attributes);
        when(repositories.getRepository(any())).thenAnswer(call -> List.of(hosted, second, hub, created).stream()
                .filter(repository -> repository.name().equals(call.getArgument(0)))
                .findFirst());
        when(repositories.getGroupMembers(created.id())).thenReturn(List.of(members));
        return created;
    }

    @AfterEach
    void stop() {
        RequestContextHolder.resetRequestAttributes();
        forwardProxy.stop(0);
    }

    @Override
    DockerProxyClient proxyClient() {
        try {
            forwardProxy = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        forwardProxy.setExecutor(task -> Thread.ofVirtual().start(task));
        forwardProxy.createContext("/", exchange -> {
            try (exchange) {
                String key = exchange.getRequestURI().getHost() + exchange.getRequestURI().getPath();
                asked.add(key);
                Object answer = internet.getOrDefault(key, 404);
                if (answer instanceof Duration pause) {
                    Thread.sleep(pause);
                    answer = 404;
                }
                if (answer instanceof Integer status) {
                    exchange.sendResponseHeaders(status, -1);
                    return;
                }
                byte[] body = (byte[]) answer;
                if (key.contains("/manifests/")) {
                    exchange.getResponseHeaders().set("Content-Type", MANIFEST);
                    exchange.getResponseHeaders().set("Docker-Content-Digest", digest(body));
                }
                boolean head = "HEAD".equals(exchange.getRequestMethod());
                exchange.sendResponseHeaders(200, head ? -1 : body.length);
                if (!head) {
                    exchange.getResponseBody().write(body);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        forwardProxy.start();
        var outbound = new OutboundProxyProperties(
                true, "127.0.0.1", forwardProxy.getAddress().getPort(), null, null, List.of());
        return new DockerProxyClient(
                new RemoteHttpClient(Duration.ofSeconds(2), Duration.ofSeconds(2), "MegaRepo", 0, outbound,
                        new OutboundNetwork()),
                new UpstreamAvailability(Duration.ofSeconds(30), new SimpleMeterRegistry()),
                Duration.ofSeconds(2), "MegaRepo", properties);
    }

    // ---- Pull ----

    @Test
    @DisplayName("an image is found in whichever member has it, and the answer names that member")
    void pull() {
        pushTo(second, "team/app", "1.0", "config of the team", "layer of the team");
        byte[] alpine = onTheInternet("library/alpine", "3", "alpine config", "alpine layer");

        assertThat(pullThroughGroup("team/app", "1.0")).isEqualTo("docker-second");
        assertThat(pullThroughGroup("library/alpine", "3")).isEqualTo("docker-hub");
        assertThat(get("v2/library/alpine/manifests/3").response())
                .isInstanceOfSatisfying(ContentResponse.class, found ->
                        assertThat(found.headers()).containsEntry("Docker-Content-Digest", digest(alpine)));
    }

    @Test
    @DisplayName("the hosted image wins, and the internet does not learn its name")
    void hostedFirst() {
        Map<String, Object> ours = pushTo(hosted, "team/app", "1.0", "ours", "our layer");
        onTheInternet("team/app", "1.0", "somebody else's", "malware");

        assertThat(content(get("v2/team/app/manifests/1.0").response())).isEqualTo(json(ours));
        assertThat(asked).isEmpty();
    }

    @Test
    @DisplayName("a registry that fails, limits or stalls is passed over")
    void failingMember() {
        group = group(Map.of(), hub, hosted, second);
        pushTo(hosted, "team/app", "1.0", "config", "layer");

        internet.put("hub.example/v2/team/app/manifests/1.0", 500);
        assertThat(get("v2/team/app/manifests/1.0").servedBy()).isEqualTo(hosted);
        internet.put("hub.example/v2/team/app/manifests/1.0", 429);
        assertThat(get("v2/team/app/manifests/1.0").servedBy()).isEqualTo(hosted);

        internet.put("hub.example/v2/team/app/manifests/1.0", Duration.ofSeconds(1));
        long start = System.nanoTime();
        assertThat(get("v2/team/app/manifests/1.0").servedBy()).isEqualTo(hosted);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(900));
        // From now on, nobody waits for it at all.
        int before = asked.size();
        assertThat(get("v2/team/app/manifests/1.0").servedBy()).isEqualTo(hosted);
        assertThat(asked).hasSize(before);
    }

    @Test
    @DisplayName("nobody has it: 404 in the format of the protocol, 502 if a member could not be asked")
    void notFound() {
        FormatResponse missing = get("v2/team/app/manifests/9").response();
        assertThat(status(missing)).isEqualTo(404);
        assertThat(errorCode(missing)).isEqualTo("MANIFEST_UNKNOWN");
        assertThat(errorCode(get("v2/team/app/blobs/" + digest(bytes("x"))).response())).isEqualTo("BLOB_UNKNOWN");
        assertThat(errorCode(get("v2/team/app/tags/list").response())).isEqualTo("NAME_UNKNOWN");

        internet.put("hub.example/v2/team/app/manifests/9", 503);
        FormatResponse unknown = get("v2/team/app/manifests/9").response();
        assertThat(status(unknown)).isEqualTo(502);
        assertThat(((ErrorResponseWithHeaders) unknown).body()).contains("UNAVAILABLE", "docker-hub");
    }

    // ---- Lists ----

    @Test
    @DisplayName("the tags of all members are listed together, page by page")
    void tags() throws IOException {
        for (String tag : List.of("1", "4", "7")) {
            pushTo(hosted, "team/app", tag, "config " + tag, "layer");
        }
        pushTo(second, "team/app", "2", "config 2", "layer");
        pushTo(second, "team/app", "4", "other config 4", "layer");
        internet.put("hub.example/v2/team/app/tags/list", bytes("{\"name\":\"team/app\",\"tags\":[\"3\",\"9\"]}"));

        assertThat(names(get("v2/team/app/tags/list").response(), "tags")).containsExactly("1", "2", "3", "4", "7", "9");
        assertThat(names(get("v2/_catalog").response(), "repositories")).containsExactly("team/app");

        ContentResponse first = (ContentResponse) get("v2/team/app/tags/list?n=2").response();
        assertThat(first.headers()).containsEntry(
                "Link", "</repository/docker-all/v2/team/app/tags/list?n=2&last=2>; rel=\"next\"");
        assertThat(names(first, "tags")).containsExactly("1", "2");
    }

    @Test
    @DisplayName("a page of one member hides what the others have behind its end")
    void pagesOfMembers() throws IOException {
        var group = new DockerGroup(null, null, null, null, null, null, null, null);
        FormatResponse all = list("a", "z");
        FormatResponse page = new ContentResponse(
                ((ContentResponse) list("b", "c")).content(), "application/json", -1, Map.of("Link", "<more>"), Map.of());

        ContentResponse merged = (ContentResponse) group.merge(List.of(all, page), "tags", null, "/self").orElseThrow();

        // "d" of the second member may follow, so "z" has to wait.
        assertThat(names(merged, "tags")).containsExactly("a", "b", "c");
        assertThat(merged.headers()).containsEntry("Link", "</self?n=3&last=c>; rel=\"next\"");
    }

    // ---- Login ----

    @Test
    @DisplayName("the group sends clients to its own token endpoint")
    void login() {
        FormatResponse answer = get("v2/").response();

        assertThat(status(answer)).isEqualTo(401);
        assertThat(((ErrorResponseWithHeaders) answer).headers().get("WWW-Authenticate"))
                .contains("/repository/docker-all/v2/token");
    }

    // ---- Push ----

    @Test
    @DisplayName("a push goes to the writable member, by way of the group")
    void push() {
        byte[] layer = bytes("layer");
        byte[] config = bytes("config");
        for (byte[] blob : List.of(layer, config)) {
            var started = (FormatResponse.EmptyResponse) put("POST", "v2/team/app/blobs/uploads", new byte[0]);
            assertThat(started.statusCode()).isEqualTo(202);
            assertThat(started.headers().get("Location")).startsWith("/repository/docker-all/v2/team/app/blobs/uploads/");
            String upload = started.headers().get("Location").substring("/repository/docker-all/".length());
            assertThat(status(put("PATCH", upload, blob))).isEqualTo(202);
            assertThat(status(put("PUT", upload + "?digest=" + digest(blob), new byte[0]))).isEqualTo(201);
        }
        assertThat(status(put("PUT", "v2/team/app/manifests/1.0", json(image(config, layer))))).isEqualTo(201);

        assertThat(pullThroughGroup("team/app", "1.0")).isEqualTo("docker-second");
    }

    @Test
    @DisplayName("layers of a base image that only the proxy has come along")
    void pushOnTopOfAProxiedImage() {
        onTheInternet("library/alpine", "3", "alpine config", "alpine layer");
        pullThroughGroup("library/alpine", "3");
        byte[] base = bytes("alpine layer");
        byte[] config = bytes("our config");

        // The client asks, is told that the layer is there, and does not upload it.
        assertThat(status(request("HEAD", "v2/team/app/blobs/" + digest(base), group).response())).isEqualTo(200);
        assertThat(status(put("POST", "v2/team/app/blobs/uploads?digest=" + digest(config), config))).isEqualTo(201);
        assertThat(status(put("PUT", "v2/team/app/manifests/1.0", json(image(config, base))))).isEqualTo(201);

        jdbc.update("DELETE FROM assets WHERE repository_id = ?", hub.id());
        internet.clear();
        assertThat(pullThroughGroup("team/app", "1.0")).isEqualTo("docker-second");
    }

    @Test
    @DisplayName("whoever may only push to the group cannot have a layer copied to where they may read it")
    void pushWithoutPermissionToRead() {
        pushTo(hosted, "secret/app", "1.0", "secret config", "secret layer");
        byte[] config = bytes("our config");
        assertThat(status(put("POST", "v2/team/app/blobs/uploads?digest=" + digest(config), config))).isEqualTo(201);
        byte[] manifest = json(image(config, bytes("secret layer")));
        when(access.mayUse(RepositoryAction.READ, "docker", "docker-all")).thenReturn(false);

        FormatResponse refused = put("PUT", "v2/team/app/manifests/1.0", manifest);

        assertThat(status(refused)).isEqualTo(400);
        assertThat(errorCode(refused)).isEqualTo("MANIFEST_BLOB_UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assets WHERE repository_id = ? AND checksum_sha256 = ?",
                Integer.class, second.id(), digest(bytes("secret layer")).substring("sha256:".length()))).isZero();

        when(access.mayUse(RepositoryAction.READ, "docker", "docker-all")).thenReturn(true);
        assertThat(status(put("PUT", "v2/team/app/manifests/1.0", manifest))).isEqualTo(201);
    }

    @Test
    @DisplayName("a layer nobody has is still an error")
    void pushWithMissingLayer() {
        FormatResponse refused = put("PUT", "v2/team/app/manifests/1.0", json(image(bytes("nowhere"))));
        assertThat(status(refused)).isEqualTo(400);
        assertThat(errorCode(refused)).isEqualTo("MANIFEST_BLOB_UNKNOWN");
    }

    @Test
    @DisplayName("a push asks what is there already; a proxy that cannot reach its upstream has no say in that")
    void pushWithoutUpstream() {
        String layer = "v2/team/app/blobs/" + digest(bytes("new layer"));
        for (String path : List.of(layer, "v2/team/app/manifests/2.0")) {
            internet.put("hub.example/" + path, 503);
            assertThat(status(request("HEAD", path, group).response())).as(path).isEqualTo(404);
            assertThat(status(get(path).response())).as("a pull of " + path).isEqualTo(502);
        }
        when(caller.mayPublish("docker-all")).thenReturn(false);
        assertThat(status(request("HEAD", layer, group).response())).as("who may not push").isEqualTo(502);
    }

    /** Docker 29.10.2 waits 30 seconds for this answer and gives the push up then (recorded). */
    @Test
    @DisplayName("nor does a push wait for an upstream that says nothing")
    void pushWithSilentUpstream() {
        String layer = "v2/team/app/blobs/" + digest(bytes("new layer"));
        String tag = "v2/team/app/manifests/2.0";
        internet.put("hub.example/" + layer, Duration.ofSeconds(1));
        internet.put("hub.example/" + tag, Duration.ofSeconds(1));

        for (String path : List.of(layer, tag)) {
            long start = System.nanoTime();
            assertThat(headAccepting(path, INDEX + ", */*")).as(path).isEqualTo(404);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(900));
        }
    }

    /** The layer is in a member that is asked after the proxy, so the proxy is asked for it as well. */
    @Test
    @DisplayName("layers of another member come along while a proxy cannot reach its upstream")
    void pushOnTopOfAnotherMemberWithoutUpstream() {
        group = group(Map.of("group", Map.of("writableMember", "docker-second")), hub, hosted, second);
        pushTo(hosted, "team/base", "1.0", "base config", "base layer");
        byte[] base = bytes("base layer");
        byte[] config = bytes("our config");
        byte[] manifest = json(image(config, base));
        for (String path : List.of(
                "blobs/" + digest(base), "blobs/" + digest(config), "manifests/1.0", "manifests/" + digest(manifest))) {
            internet.put("hub.example/v2/team/app/" + path, 503);
        }

        assertThat(status(request("HEAD", "v2/team/app/blobs/" + digest(base), group).response())).isEqualTo(200);
        assertThat(status(request("HEAD", "v2/team/app/blobs/" + digest(config), group).response())).isEqualTo(404);
        assertThat(status(put("POST", "v2/team/app/blobs/uploads?digest=" + digest(config), config))).isEqualTo(201);
        assertThat(status(put("PUT", "v2/team/app/manifests/1.0", manifest))).isEqualTo(201);

        // From here on the image does not need the other member.
        assertThat(asked).contains("hub.example/v2/team/app/blobs/" + digest(base));
        jdbc.update("DELETE FROM assets WHERE repository_id = ?", hosted.id());
        blobDeletions.purge();
        assertThat(pullThroughGroup("team/app", "1.0")).isEqualTo("docker-second");
    }

    /** The first look finds the tag free. That another push has taken it shows when it is stored. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("the push that comes second is refused without the name of the member")
    void overtakenPush(boolean onceByPolicy) {
        RepositoryConfig member = onceByPolicy
                ? repository("docker-secret", RepositoryType.HOSTED, Map.of("storage", Map.of("writePolicy", "ALLOW_ONCE")))
                : second.withoutReplacing();
        pushTo(member, "team/app", "other", "fast config", "layer");
        pushTo(member, "team/app", "another", "slow config", "layer");
        byte[] fast = json(image(bytes("fast config"), bytes("layer")));
        byte[] slow = json(image(bytes("slow config"), bytes("layer")));
        String path = "v2/team/app/manifests/1.0";
        var request = new MockHttpServletRequest("PUT", "/repository/docker-all/" + path) {
            private boolean overtaken;

            @Override
            public String getRemoteUser() { // Asked for between the two decisions
                if (!overtaken) {
                    overtaken = true;
                    assertThat(status(registry.handleHostedPut(
                            member, path, servletRequest("PUT", path, fast, member)))).isEqualTo(201);
                }
                return "alice";
            }
        };
        request.setContent(slow);
        request.setContentType(MANIFEST);

        var refused = (ErrorResponseWithHeaders)
                registry.handleHostedPut(member.hiddenBehind("docker-all"), path, request);

        assertThat(refused.statusCode()).isEqualTo(onceByPolicy ? 400 : 403);
        assertThat(refused.message() + refused.body())
                .contains("docker-all", "team/app:1.0 already exists")
                .doesNotContain(member.name());
        assertThat(jdbc.queryForObject("SELECT checksum_sha256 FROM assets WHERE repository_id = ? AND path = ?",
                String.class, member.id(), path)).isEqualTo(digest(fast).substring("sha256:".length()));
    }

    private static final String DOCKER_MANIFEST = "application/vnd.docker.distribution.manifest.v2+json";
    private static final String DOCKER_LIST = "application/vnd.docker.distribution.manifest.list.v2+json";
    private static final String SCHEMA_1 = "application/vnd.docker.distribution.manifest.v1+json,"
            + "application/vnd.docker.distribution.manifest.v1+prettyjws";
    private static final String ALL = String.join(", ", DOCKER_MANIFEST, DOCKER_LIST, MANIFEST, INDEX);

    /**
     * Every HEAD for a manifest that the clients have sent, recorded with
     * {@code test-projects/clients/clients.py --record}. Clients that are not here send none.
     */
    static Stream<Arguments> headsBeforeAPush() {
        return Stream.of(
                arguments("Docker 29.10.2, containerd store, index", "2.0", INDEX + ", */*"),
                arguments("Docker 29.10.2, containerd store, platform", "digest", MANIFEST + ", */*"),
                arguments("BuildKit 0.35.2, index or cache", "2.0", INDEX + ", */*"),
                arguments("BuildKit 0.35.2, one platform", "2.0", MANIFEST + ", */*"),
                arguments("containerd 2.4.3 (ctr), index", "2.0", INDEX + ", */*"),
                arguments("containerd 2.4.3 (ctr), platform", "digest", MANIFEST + ", */*"),
                arguments("Helm 3.22.2 and 4.3.3", "digest", ALL + ", application/vnd.oci.artifact.manifest.v1+json"),
                arguments("crane 0.22.1, platform", "digest",
                        String.join(",", SCHEMA_1, DOCKER_MANIFEST, MANIFEST, DOCKER_LIST, INDEX)),
                arguments("crane 0.22.1, index", "2.0",
                        String.join(",", SCHEMA_1, DOCKER_MANIFEST, MANIFEST, DOCKER_LIST, INDEX)));
    }

    static Stream<Arguments> headsBeforeAPull() {
        return Stream.of(
                arguments("Docker 29.10.2, containerd store", "2.0", ALL + ", */*"),
                arguments("Docker 29.10.2, containerd store, by digest", "digest", ALL + ", */*"),
                // In a different order every time.
                arguments("Docker 29.10.2, overlay2 store", "2.0",
                        String.join(",", DOCKER_LIST, INDEX, MANIFEST, DOCKER_MANIFEST)),
                arguments("BuildKit 0.35.2, FROM", "2.0", ALL + ", */*"),
                arguments("containerd 2.4.3 (ctr)", "2.0", ALL + ", */*"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("headsBeforeAPush")
    @DisplayName("a push asks what is there already, and a proxy without upstream has no say in that")
    void looksBeforeAPush(String client, String reference, String accept) {
        assertThat(headWithoutUpstream(reference, accept)).isEqualTo(404);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("headsBeforeAPull")
    @DisplayName("a pull is told that the proxy could not be asked, and not that there is no such image")
    void looksBeforeAPull(String client, String reference, String accept) {
        assertThat(headWithoutUpstream(reference, accept)).isEqualTo(502);
    }

    private int headWithoutUpstream(String reference, String accept) {
        String path = "v2/team/app/manifests/"
                + (reference.equals("digest") ? digest(bytes("manifest")) : reference);
        internet.put("hub.example/" + path, 503);
        return headAccepting(path, accept);
    }

    /**
     * Docker 29.10.2 asks for the signatures of an image after it has the manifest (recorded). It
     * takes a 404 for "none" and gives up with anything else, although it has all it needs.
     */
    @Test
    @DisplayName("an image can be pulled while a proxy cannot reach its upstream, signatures or not")
    void referrersWithoutUpstream() {
        pushTo(second, "team/app", "1.0", "config", "layer");
        String referrers = "v2/team/app/manifests/sha256-" + digest(bytes("manifest")).substring("sha256:".length());
        internet.put("hub.example/" + referrers, 503);

        assertThat(status(get("v2/team/app/manifests/1.0").response())).isEqualTo(200);
        assertThat(errorCode(get(referrers).response())).isEqualTo("MANIFEST_UNKNOWN");
        assertThat(status(get(referrers).response())).isEqualTo(404);
        assertThat(status(registry.handleProxyGet(
                hub, referrers, servletRequest("GET", referrers, new byte[0], hub)))).as("the proxy itself").isEqualTo(404);
    }

    private int headAccepting(String path, String... types) {
        var request = servletRequest("HEAD", path, new byte[0], group);
        for (String type : types) {
            request.addHeader("Accept", type);
        }
        return status(groups.handleGet(group, path, request).response());
    }

    @Test
    @DisplayName("without a writable member a push is refused")
    void pushWithoutWritableMember() {
        group = group(Map.of(), hosted, second, hub);

        FormatResponse refused = put("POST", "v2/team/app/blobs/uploads", new byte[0]);

        assertThat(status(refused)).isEqualTo(405);
        assertThat(errorCode(refused)).isEqualTo("UNSUPPORTED");
    }

    // ---- Helpers ----

    private GroupResponse get(String path) {
        return request("GET", path, group);
    }

    private GroupResponse request(String method, String path, RepositoryConfig repository) {
        MockHttpServletRequest request = servletRequest(method, path, new byte[0], repository);
        return groups.handleGet(repository, path.split("\\?")[0], request);
    }

    private FormatResponse put(String method, String path, byte[] body) {
        return groups.handlePut(group, path.split("\\?")[0], servletRequest(method, path, body, group));
    }

    private static MockHttpServletRequest servletRequest(
            String method, String path, byte[] body, RepositoryConfig repository) {
        String[] parts = path.split("\\?", 2);
        var request = new MockHttpServletRequest(method, "/repository/" + repository.name() + "/" + parts[0]);
        request.setQueryString(parts.length == 2 ? parts[1] : null);
        request.setContent(body);
        if (path.contains("/manifests/")) {
            request.setContentType(MANIFEST);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    /** @return the member the manifest came from */
    private String pullThroughGroup(String image, String tag) {
        GroupResponse head = request("HEAD", "v2/" + image + "/manifests/" + tag, group);
        String digest = ((ContentResponse) head.response()).headers().get("Docker-Content-Digest");
        GroupResponse found = get("v2/" + image + "/manifests/" + digest);
        try {
            JsonNode manifest = JSON.readTree(content(found.response()));
            assertComplete(image, manifest.path("config").path("digest").asText());
            manifest.path("layers").forEach(layer -> assertComplete(image, layer.path("digest").asText()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found.servedBy().name();
    }

    private void assertComplete(String image, String digest) {
        assertThat(digest(content(get("v2/" + image + "/blobs/" + digest).response()))).isEqualTo(digest);
    }

    private Map<String, Object> pushTo(
            RepositoryConfig repository, String image, String tag, String config, String layer) {
        RepositoryConfig usual = hosted;
        hosted = repository;
        try {
            return pushImage(image, tag, config, layer);
        } finally {
            hosted = usual;
        }
    }

    private byte[] onTheInternet(String image, String tag, String config, String layer) {
        byte[] manifest = json(image(bytes(config), bytes(layer)));
        String base = "hub.example/v2/" + image;
        internet.put(base + "/manifests/" + tag, manifest);
        internet.put(base + "/manifests/" + digest(manifest), manifest);
        internet.put(base + "/blobs/" + digest(bytes(config)), bytes(config));
        internet.put(base + "/blobs/" + digest(bytes(layer)), bytes(layer));
        return manifest;
    }

    private static FormatResponse list(String... tags) {
        byte[] body = json(Map.of("name", "team/app", "tags", List.of(tags)));
        return new ContentResponse(new java.io.ByteArrayInputStream(body), "application/json", body.length, Map.of(), Map.of());
    }

    private static List<String> names(FormatResponse response, String field) throws IOException {
        JsonNode names = JSON.readTree(content(response)).path(field);
        return StreamSupport.stream(names.spliterator(), false).map(JsonNode::asText).toList();
    }
}
