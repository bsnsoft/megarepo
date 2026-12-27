package de.bsnsoft.megarepo.rest.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.proxy.ProxySettingsValidator;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Upstream passwords are write-only: no response contains one, and an update that comes
 * back without one neither deletes it nor lets it travel to another server.
 *
 * <p>Addresses are literal documentation IPs, so that the SSRF check needs no DNS.
 */
class RepositoryCredentialsTest {

    private static final String UPSTREAM = "https://203.0.113.10/maven2/";
    private static final String PASSWORD = "up-s3cret";
    private static final String PROXY_PASSWORD = "px-s3cret";

    private final ObjectMapper json = new ObjectMapper();
    private final RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);

    private MockMvc mockMvc;
    private RepositoryEntity entity;

    @BeforeEach
    void setUp() {
        FormatRegistry formats = mock(FormatRegistry.class);
        when(formats.getSupportedFormats()).thenReturn(Set.of("maven2"));
        BlobStoreJpaRepository blobStores = mock(BlobStoreJpaRepository.class);
        when(blobStores.existsById("default")).thenReturn(true);
        when(repositories.save(any())).thenAnswer(call -> entity = call.getArgument(0));
        when(repositories.findByName(anyString())).thenAnswer(call -> Optional.ofNullable(entity));
        when(repositories.findAll()).thenAnswer(call -> List.of(entity));

        mockMvc = Jackson2MockMvc.standaloneSetup(new RepositoryController(
                        repositories, blobStores, mock(GroupMemberJpaRepository.class),
                        mock(ComponentJpaRepository.class), mock(AssetJpaRepository.class), formats,
                        new RepositoryAccess(mock(AccessData.class), null, null, null),
                        mock(UpstreamAvailability.class), mock(ProxySettingsValidator.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // ── Reading ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("no response contains a password, wherever it is stored")
    void responsesContainNoPassword() throws Exception {
        store(Map.of(
                "remoteUrl", "https://bob:url-s3cret@203.0.113.10/maven2/",
                "username", "bob",
                "password", PASSWORD,
                "authentication", Map.of("username", "old", "password", "old-s3cret"),
                "httpProxy", Map.of("host", "203.0.113.99", "port", 3128, "username", "px", "password", PROXY_PASSWORD)));

        String list = body(get("/api/v1/repositories"));
        String single = body(get("/api/v1/repositories/maven-proxy"));

        for (String response : List.of(list, single)) {
            assertThat(response).doesNotContain("s3cret").contains("\"username\":\"bob\"", "\"passwordSet\":true");
        }
        assertThat(proxyOf(single)).containsEntry("remoteUrl", UPSTREAM);
    }

    @Test
    @DisplayName("creating and updating do not echo the password either")
    void writesDoNotEchoThePassword() throws Exception {
        String created = body(post("/api/v1/repositories")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                        "name", "maven-proxy", "format", "maven2", "type", "PROXY", "online", true,
                        "blobStoreName", "default",
                        "attributes", Map.of("proxy", credentials(UPSTREAM, "bob", PASSWORD))))));
        assertThat(created).doesNotContain(PASSWORD);
        assertThat(proxyOf(created)).containsEntry("passwordSet", true);
        assertThat(stored()).isEqualTo(credentials(UPSTREAM, "bob", PASSWORD));

        assertThat(update(credentials(UPSTREAM, "bob", "n3w-s3cret"), 200)).doesNotContain("s3cret");
        assertThat(stored()).isEqualTo(credentials(UPSTREAM, "bob", "n3w-s3cret"));
    }

    // ── Keeping, replacing, removing ────────────────────────────────────

    @Test
    @DisplayName("sending back what was read keeps every password")
    void roundTripKeepsThePasswords() throws Exception {
        Map<String, Object> proxy = Map.of(
                "remoteUrl", UPSTREAM,
                "username", "bob",
                "password", PASSWORD,
                "authentication", Map.of("username", "old", "password", "old-s3cret"),
                "httpProxy", Map.of("host", "203.0.113.99", "port", 3128, "username", "px", "password", PROXY_PASSWORD));
        store(proxy);

        update(proxyOf(body(get("/api/v1/repositories/maven-proxy"))), 200);

        // Equal, so the passwordSet markers of the response were not stored either.
        assertThat(stored()).isEqualTo(proxy);
    }

    @ParameterizedTest(name = "password: \"{0}\"")
    @ValueSource(strings = {"", "  ", UpstreamCredentials.PLACEHOLDER})
    void anEmptyPasswordOrThePlaceholderKeepsTheStoredOne(String password) throws Exception {
        store(credentials(UPSTREAM, "bob", PASSWORD));

        update(credentials("https://203.0.113.10:443/other/", "alice", password), 200);

        assertThat(stored()).isEqualTo(credentials("https://203.0.113.10:443/other/", "alice", PASSWORD));
    }

    @Test
    void leavingOutTheCredentialsKeepsThem() throws Exception {
        store(credentials(UPSTREAM, "bob", PASSWORD));
        update(Map.of("remoteUrl", UPSTREAM, "cacheTtlMinutes", 5), 200);
        assertThat(stored()).containsEntry("username", "bob").containsEntry("password", PASSWORD)
                .containsEntry("cacheTtlMinutes", 5);

        store(Map.of("remoteUrl", UPSTREAM, "authentication", Map.of("username", "old", "password", "old-s3cret")));
        update(Map.of("remoteUrl", UPSTREAM), 200);
        assertThat(stored()).containsEntry("authentication", Map.of("username", "old", "password", "old-s3cret"));
    }

    @Test
    void aNewPasswordWithoutUserNameReplacesTheStoredOne() throws Exception {
        store(credentials(UPSTREAM, "bob", PASSWORD));

        update(Map.of("remoteUrl", UPSTREAM, "password", "n3w-s3cret"), 200);

        assertThat(stored()).isEqualTo(credentials(UPSTREAM, "bob", "n3w-s3cret"));
    }

    @Test
    void anEmptyUserNameRemovesTheCredentials() throws Exception {
        store(credentials(UPSTREAM, "bob", PASSWORD));
        update(Map.of("remoteUrl", UPSTREAM, "username", ""), 200);
        assertThat(stored()).isEqualTo(Map.of("remoteUrl", UPSTREAM));

        store(Map.of("remoteUrl", UPSTREAM, "authentication", Map.of("username", "old", "password", "old-s3cret")));
        update(Map.of("remoteUrl", UPSTREAM, "username", ""), 200);
        assertThat(stored()).isEqualTo(Map.of("remoteUrl", UPSTREAM));
    }

    @Test
    void droppingTheHttpProxyDropsItsPassword() throws Exception {
        store(Map.of(
                "remoteUrl", UPSTREAM, "username", "bob", "password", PASSWORD,
                "httpProxy", Map.of("host", "203.0.113.99", "port", 3128, "username", "px", "password", PROXY_PASSWORD)));

        update(Map.of("remoteUrl", UPSTREAM, "username", "bob"), 200);

        assertThat(stored()).isEqualTo(credentials(UPSTREAM, "bob", PASSWORD));
    }

    @Test
    void thePlaceholderIsNeverStoredAsAPassword() throws Exception {
        store(Map.of("remoteUrl", UPSTREAM));

        update(credentials(UPSTREAM, "bob", UpstreamCredentials.PLACEHOLDER), 200);

        assertThat(stored()).isEqualTo(Map.of("remoteUrl", UPSTREAM, "username", "bob"));
    }

    // ── The password stays with its server ──────────────────────────────

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "https://203.0.113.66/maven2/",
        "http://203.0.113.10/maven2/",
        "https://203.0.113.10:8443/maven2/",
        "https://203.0.113.10@203.0.113.66/maven2/",
    })
    void aStoredPasswordIsNotKeptForAnotherServer(String elsewhere) throws Exception {
        Map<String, Object> flat = credentials(UPSTREAM, "bob", PASSWORD);
        Map<String, Object> block =
                Map.of("remoteUrl", UPSTREAM, "authentication", Map.of("username", "bob", "password", PASSWORD));

        assertRejected(flat, Map.of("remoteUrl", elsewhere));
        assertRejected(flat, credentials(elsewhere, "bob", ""));
        assertRejected(flat, credentials(elsewhere, "bob", UpstreamCredentials.PLACEHOLDER));
        assertRejected(block, Map.of("remoteUrl", elsewhere));
        assertRejected(block, Map.of("remoteUrl", elsewhere, "authentication", Map.of("username", "bob")));
    }

    private void assertRejected(Map<String, Object> storedProxy, Map<String, Object> request) throws Exception {
        store(storedProxy);
        assertThat(update(request, 400)).contains("Enter the upstream password again").doesNotContain(PASSWORD);
        assertThat(stored()).isEqualTo(storedProxy);
    }

    @Test
    void theUpstreamCanBeMovedWithANewPasswordOrWithoutCredentials() throws Exception {
        String elsewhere = "https://203.0.113.66/maven2/";

        store(credentials(UPSTREAM, "bob", PASSWORD));
        update(credentials(elsewhere, "bob", "n3w-s3cret"), 200);
        assertThat(stored()).isEqualTo(credentials(elsewhere, "bob", "n3w-s3cret"));

        store(credentials(UPSTREAM, "bob", PASSWORD));
        update(Map.of("remoteUrl", elsewhere, "username", ""), 200);
        assertThat(stored()).isEqualTo(Map.of("remoteUrl", elsewhere));

        // Nothing secret stored, nothing to ask for.
        store(credentials(UPSTREAM, "token-only", ""));
        update(credentials(elsewhere, "token-only", ""), 200);
    }

    @Test
    @DisplayName("neither password follows a changed HTTP proxy")
    void aStoredPasswordIsNotKeptForAnotherHttpProxy() throws Exception {
        Map<String, Object> foreign = Map.of("host", "203.0.113.66", "port", 3128);

        // An http:// upstream request passes through the proxy with its Authorization header.
        store(credentials("http://203.0.113.10/", "bob", PASSWORD));
        update(Map.of("remoteUrl", "http://203.0.113.10/", "username", "bob", "httpProxy", foreign), 400);

        store(Map.of("remoteUrl", UPSTREAM,
                "httpProxy", Map.of("host", "203.0.113.99", "port", 3128, "username", "px", "password", PROXY_PASSWORD)));
        update(Map.of("remoteUrl", UPSTREAM, "httpProxy", foreign), 400);
        update(Map.of("remoteUrl", UPSTREAM,
                "httpProxy", Map.of("host", "203.0.113.99", "port", 3129, "username", "px")), 400);
        // Moving the upstream does not concern the HTTP proxy's own password.
        update(Map.of("remoteUrl", "https://203.0.113.66/",
                "httpProxy", Map.of("host", "203.0.113.99", "port", "3128", "username", "px")), 200);
        assertThat(json.writeValueAsString(stored())).contains(PROXY_PASSWORD);
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private static Map<String, Object> credentials(String remoteUrl, String username, String password) {
        return Map.of("remoteUrl", remoteUrl, "username", username, "password", password);
    }

    private void store(Map<String, Object> proxy) {
        entity = new RepositoryEntity();
        entity.setId(UUID.randomUUID());
        entity.setName("maven-proxy");
        entity.setFormat("maven2");
        entity.setType("PROXY");
        entity.setOnline(true);
        entity.setBlobStoreName("default");
        entity.setAttributes(Map.of("proxy", proxy));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> stored() {
        return (Map<String, Object>) entity.getAttributes().get("proxy");
    }

    private String update(Map<String, Object> proxy, int expectedStatus) throws Exception {
        var response = mockMvc.perform(put("/api/v1/repositories/maven-proxy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                Map.of("online", true, "attributes", Map.of("proxy", proxy)))))
                .andReturn()
                .getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
        return response.getContentAsString();
    }

    private String body(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse().getContentAsString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> proxyOf(String response) throws Exception {
        var attributes = (Map<String, Object>) json.readValue(response, Map.class).get("attributes");
        return (Map<String, Object>) attributes.get("proxy");
    }
}
