package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.IpNetwork;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoutingRuleJpaRepository;
import de.bsnsoft.megarepo.repository.proxy.ProxySettingsValidator;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import de.bsnsoft.megarepo.repository.proxy.RemoteHttpClient;
import de.bsnsoft.megarepo.repository.proxy.UpstreamAvailability;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import de.bsnsoft.megarepo.rest.dto.repository.CreateRepositoryRequest;
import de.bsnsoft.megarepo.rest.dto.repository.UpdateRepositoryRequest;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class RepositoryControllerTest {

    private final OutboundNetwork network = new OutboundNetwork();
    private final RoutingRuleJpaRepository routingRules = mock(RoutingRuleJpaRepository.class);

    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private RepositoryJpaRepository repositoryJpaRepository;

    @Mock
    private BlobStoreJpaRepository blobStoreJpaRepository;

    @Mock
    private de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository groupMemberJpaRepository;

    @Mock
    private de.bsnsoft.megarepo.database.repository.ComponentJpaRepository componentJpaRepository;

    @Mock
    private de.bsnsoft.megarepo.database.repository.AssetJpaRepository assetJpaRepository;

    @Mock
    private FormatRegistry formatRegistry;

    @Mock
    private UpstreamAvailability upstreamAvailability;

    @BeforeEach
    void setUp() {
        var controller = new RepositoryController(repositoryJpaRepository, blobStoreJpaRepository, groupMemberJpaRepository, componentJpaRepository, assetJpaRepository, formatRegistry,
                new RepositoryAccess(mock(AccessData.class), null, null, null), upstreamAvailability,
                new ProxySettingsValidator(new RemoteHttpClient(
                        Duration.ofSeconds(1), Duration.ofSeconds(1), "MegaRepo/test", 0, OutboundProxyProperties.disabled(), network),
                        new RoutingRules(routingRules, repositoryJpaRepository)));
        mockMvc = Jackson2MockMvc.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listRepositories_returnsAll() throws Exception {
        var repo1 = createRepositoryEntity("maven-releases", "maven2", "HOSTED");
        var repo2 = createRepositoryEntity("npm-hosted", "npm", "HOSTED");

        when(repositoryJpaRepository.findAll()).thenReturn(List.of(repo1, repo2));

        mockMvc.perform(get("/api/v1/repositories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].name").value("maven-releases"))
                .andExpect(jsonPath("$[0].format").value("maven2"))
                .andExpect(jsonPath("$[0].type").value("HOSTED"))
                .andExpect(jsonPath("$[0].url").value("/repository/maven-releases"))
                .andExpect(jsonPath("$[1].name").value("npm-hosted"))
                .andExpect(jsonPath("$[1].format").value("npm"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "http://127.0.0.1:8080/|127.0.0.1",
        "http://169.254.169.254/latest/meta-data/|169.254.169.254",
        "http://10.1.2.3/|10.1.2.3",
        "ftp://repo.example/|Only http and https",
        "http:///maven2|valid host",
        "http://no-such-host.invalid/|Cannot resolve host: no-such-host.invalid"
    })
    void createProxy_refusesAnUpstreamItWouldNotContact(String url, String reason) throws Exception {
        createProxy(url, status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString(reason)));
    }

    @Test
    void createProxy_acceptsAPrivateNetworkOnceItIsAllowed() throws Exception {
        network.useAddresses(AddressPolicy.allowing(List.of(IpNetwork.parse("10.1.0.0/16"))), Set.of());
        createProxy("http://10.1.2.3/", status().isCreated());
        createProxy("http://10.2.2.3/", status().isBadRequest());
    }

    @Test
    void createProxy_leavesNamesToTheForwardProxy() throws Exception {
        network.useProxy(new OutboundProxy("proxy.corp.example", 3128, null, null, List.of("*.corp.example")));

        createProxy("https://no-such-host.invalid/", status().isCreated());
        createProxy("https://nexus.corp.example/", status().isBadRequest());
        // The proxy would connect to itself, or to the metadata service of its cloud.
        createProxy("http://localhost/", status().isBadRequest());
        createProxy("http://metadata.google.internal/", status().isBadRequest());
        createProxy("http://2852039166/", status().isBadRequest());
    }

    private ResultActions createProxy(String url, ResultMatcher expected) throws Exception {
        lenient().when(formatRegistry.getSupportedFormats()).thenReturn(Set.of("raw"));
        lenient().when(blobStoreJpaRepository.existsById("default")).thenReturn(true);
        lenient().when(repositoryJpaRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        var request = new CreateRepositoryRequest(
                "mirror", "raw", "PROXY", true, "default", Map.of("proxy", Map.of("remoteUrl", url)));
        return mockMvc.perform(post("/api/v1/repositories")
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(request)))
                .andExpect(expected);
    }

    @Test
    void getRepository_saysWhyItsUpstreamIsSkipped() throws Exception {
        when(repositoryJpaRepository.findByName("maven-central"))
                .thenReturn(Optional.of(createRepositoryEntity("maven-central", "maven2", "PROXY")));
        when(upstreamAvailability.outageOf("maven-central"))
                .thenReturn(Optional.of("the connection failed"), Optional.empty());

        mockMvc.perform(get("/api/v1/repositories/maven-central"))
                .andExpect(jsonPath("$.upstreamOutage").value("the connection failed"));
        mockMvc.perform(get("/api/v1/repositories/maven-central"))
                .andExpect(jsonPath("$.upstreamOutage").value(nullValue()));
    }

    /** Without its writable member, nobody could publish through the group any more. */
    @Test
    void updateMembers_keepsTheOtherSettingsOfTheGroup() throws Exception {
        var group = createRepositoryEntity("npm-public", "npm", "GROUP");
        group.setAttributes(Map.of("group", Map.of(
                "memberNames", List.of("npm-proxy", "npm-hosted"), "writableMember", "npm-hosted")));
        when(repositoryJpaRepository.findByName("npm-public")).thenReturn(Optional.of(group));

        mockMvc.perform(put("/api/v1/repositories/npm-public/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[\"npm-hosted\", \"npm-proxy\"]"))
                .andExpect(status().isOk());

        assertEquals(Map.of("group", Map.of(
                        "memberNames", List.of("npm-hosted", "npm-proxy"), "writableMember", "npm-hosted")),
                group.getAttributes());
        mockMvc.perform(get("/api/v1/repositories/npm-public"))
                .andExpect(jsonPath("$.attributes.group.writableMember").value("npm-hosted"));
    }

    @Test
    void getRepository_found() throws Exception {
        var entity = createRepositoryEntity("maven-releases", "maven2", "HOSTED");
        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.of(entity));

        mockMvc.perform(get("/api/v1/repositories/maven-releases"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("maven-releases"))
                .andExpect(jsonPath("$.format").value("maven2"))
                .andExpect(jsonPath("$.type").value("HOSTED"))
                .andExpect(jsonPath("$.online").value(true))
                .andExpect(jsonPath("$.url").value("/repository/maven-releases"));
    }

    @Test
    void getRepository_notFound_returns404() throws Exception {
        when(repositoryJpaRepository.findByName("nonexistent")).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/repositories/nonexistent"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    void createRepository_returns201() throws Exception {
        var request = new CreateRepositoryRequest(
                "maven-releases", "maven2", "HOSTED", true, "default", Map.of());

        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.empty());
        when(formatRegistry.getSupportedFormats()).thenReturn(Set.of("maven2", "npm", "pypi", "raw"));
        when(blobStoreJpaRepository.existsById("default")).thenReturn(true);

        var savedEntity = createRepositoryEntity("maven-releases", "maven2", "HOSTED");
        when(repositoryJpaRepository.save(any(RepositoryEntity.class))).thenReturn(savedEntity);

        mockMvc.perform(post("/api/v1/repositories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/repositories/maven-releases"))
                .andExpect(jsonPath("$.name").value("maven-releases"))
                .andExpect(jsonPath("$.format").value("maven2"))
                .andExpect(jsonPath("$.type").value("HOSTED"));
    }

    @Test
    void updateRepository_returns200() throws Exception {
        var entity = createRepositoryEntity("maven-releases", "maven2", "HOSTED");
        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.of(entity));
        when(repositoryJpaRepository.save(any(RepositoryEntity.class))).thenReturn(entity);

        var request = new UpdateRepositoryRequest(
                false, Map.of("maven", Map.of("versionPolicy", "RELEASE")));

        mockMvc.perform(put("/api/v1/repositories/maven-releases")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("maven-releases"))
                .andExpect(jsonPath("$.format").value("maven2"));

        verify(repositoryJpaRepository).save(any(RepositoryEntity.class));
    }

    @Test
    void updateRepository_notFound_returns404() throws Exception {
        when(repositoryJpaRepository.findByName("nonexistent")).thenReturn(Optional.empty());

        var request = new UpdateRepositoryRequest(true, Map.of());

        mockMvc.perform(put("/api/v1/repositories/nonexistent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isNotFound());
    }

    @Test
    void deleteRepository_returns204() throws Exception {
        var entity = createRepositoryEntity("maven-releases", "maven2", "HOSTED");
        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.of(entity));

        mockMvc.perform(delete("/api/v1/repositories/maven-releases"))
                .andExpect(status().isNoContent());

        verify(repositoryJpaRepository).delete(entity);
    }

    private static RepositoryEntity createRepositoryEntity(String name, String format, String type) {
        var entity = new RepositoryEntity();
        entity.setId(UUID.randomUUID());
        entity.setName(name);
        entity.setFormat(format);
        entity.setType(type);
        entity.setOnline(true);
        entity.setBlobStoreName("default");
        entity.setAttributes(Map.of());
        entity.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        entity.setUpdatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return entity;
    }
}
