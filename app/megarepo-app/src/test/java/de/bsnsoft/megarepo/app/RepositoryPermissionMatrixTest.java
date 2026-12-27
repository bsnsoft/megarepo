package de.bsnsoft.megarepo.app;

import de.bsnsoft.megarepo.app.EndpointAuthorizationInventory.Decision;
import de.bsnsoft.megarepo.app.EndpointAuthorizationInventory.Enforced;
import de.bsnsoft.megarepo.app.EndpointAuthorizationInventoryTest.Endpoint;
import de.bsnsoft.megarepo.database.entity.AnonymousAccessSettingsEntity;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryPermissionSettingsEntity;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.AnonymousAccessJpaRepository;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryPermissionSettingsJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoleJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoleJpaRepository.RoleItem;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.SecurityConfig;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static de.bsnsoft.megarepo.app.EndpointAuthorizationInventoryTest.PATH_SAMPLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Role × endpoint × method, with permissions per repository enforced.
 *
 * <p>The endpoints are all there are, enumerated like in {@link EndpointAuthorizationInventoryTest};
 * what each needs comes from {@link EndpointAuthorizationInventory}, and what each role allows is
 * written down in {@link Role}. Both are put together and compared with the answer of the real
 * filter chain. Neither side knows how {@code RepositoryAuthorization} comes to its answer.
 *
 * <p>The table is written to {@code build/reports/repository-permissions.md}.
 */
@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = {SecurityConfig.class, EndpointAuthorizationInventoryTest.TestConfig.class})
class RepositoryPermissionMatrixTest {

    /** The repository the sampled paths are about, and one that has nothing to do with them. */
    private static final String REPOSITORY = PATH_SAMPLE;
    private static final String OTHER = "other";

    private static final UUID REPOSITORY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID STORED_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static final Set<Enforced> READING = Set.of(Enforced.READ, Enforced.BROWSE, Enforced.READ_SETTINGS);
    private static final Set<Enforced> PUBLISHING = Set.of(Enforced.ADD, Enforced.ADD_OR_EDIT);
    private static final Set<Enforced> SETTINGS = Set.of(
            Enforced.READ_SETTINGS, Enforced.ADD_SETTINGS, Enforced.EDIT_SETTINGS, Enforced.DELETE_SETTINGS);

    /** A caller: the privileges of its role, and what they are supposed to allow in {@link #REPOSITORY}. */
    enum Role {
        /** No account, anonymous access off. */
        NOBODY(Set.of()),
        /** No account, anonymous access on, with a role that could do everything. */
        GUEST(Set.of(Enforced.READ), "nx-repository-view-*-*-*", "nx-repository-admin-*-*-*"),
        GUEST_OF_ANOTHER_REPOSITORY(Set.of(), "nx-repository-view-raw-other-*"),

        NO_ROLE(Set.of()),
        /** {@code nx-viewer} and {@code nx-anonymous}. */
        READER(READING, "nx-repository-view-*-*-browse", "nx-repository-view-*-*-read"),
        READER_HERE(READING, "nx-repository-view-raw-probe-browse", "nx-repository-view-raw-probe-read"),
        READER_ELSEWHERE(Set.of(), "nx-repository-view-raw-other-browse", "nx-repository-view-raw-other-read"),
        READER_OF_ANOTHER_FORMAT(Set.of(), "nx-repository-view-npm-*-read"),
        /** Sees it in the web UI, cannot download. */
        BROWSER(Set.of(Enforced.BROWSE, Enforced.READ_SETTINGS), "nx-repository-view-raw-probe-browse"),
        /** {@code nx-publisher}. */
        PUBLISHER(union(READING, PUBLISHING),
                "nx-repository-view-*-*-browse", "nx-repository-view-*-*-read",
                "nx-repository-view-*-*-add", "nx-repository-view-*-*-edit"),
        PUBLISHER_HERE(union(READING, PUBLISHING),
                "nx-repository-view-raw-probe-browse", "nx-repository-view-raw-probe-read",
                "nx-repository-view-raw-probe-add", "nx-repository-view-raw-probe-edit"),
        PUBLISHER_ELSEWHERE_READER_HERE(READING,
                "nx-repository-view-raw-probe-read",
                "nx-repository-view-raw-other-read", "nx-repository-view-raw-other-add",
                "nx-repository-view-raw-other-edit", "nx-repository-view-raw-other-delete"),
        ADD_ONLY(PUBLISHING, "nx-repository-view-raw-probe-add"),
        EDIT_ONLY(Set.of(Enforced.ADD_OR_EDIT), "nx-repository-view-raw-probe-edit"),
        DELETE_ONLY(Set.of(Enforced.DELETE), "nx-repository-view-raw-probe-delete"),
        EVERYTHING_IN_IT(union(READING, PUBLISHING, Set.of(Enforced.DELETE)), "nx-repository-view-raw-probe-*"),
        /** {@code nx-repository-manager}. */
        MANAGER(union(READING, SETTINGS),
                "nx-repository-admin-*-*-*", "nx-repository-view-*-*-browse", "nx-repository-view-*-*-read"),
        SETTINGS_HERE(SETTINGS, "nx-repository-admin-raw-probe-*"),
        SETTINGS_ELSEWHERE(Set.of(Enforced.ADD_SETTINGS), "nx-repository-admin-raw-other-*"),
        ADMINISTRATOR(Set.of(Enforced.values()));

        private final Set<Enforced> allowed;
        private final List<String> privileges;

        Role(Set<Enforced> allowed, String... privileges) {
            this.allowed = allowed;
            this.privileges = List.of(privileges);
        }

        boolean isAccount() {
            return ordinal() >= NO_ROLE.ordinal();
        }

        /** As the chain sees it. */
        String id() {
            return this == ADMINISTRATOR ? SecurityConfig.ADMIN_ROLE : "test-" + name();
        }

        @SafeVarargs
        private static Set<Enforced> union(Set<Enforced>... sets) {
            return Arrays.stream(sets).flatMap(Set::stream).collect(Collectors.toSet());
        }
    }

    private record Item(String roleId, String item) implements RoleItem {

        @Override
        public String getRoleId() {
            return roleId;
        }

        @Override
        public String getItem() {
            return item;
        }
    }

    @Autowired private WebApplicationContext context;
    @Autowired private AccessData accessData;
    @Autowired private RepositoryPermissionSettingsJpaRepository settingsRepository;
    @Autowired private RoleJpaRepository roleRepository;
    @Autowired private RepositoryJpaRepository repositoryRepository;
    @Autowired private GroupMemberJpaRepository groupMemberRepository;
    @Autowired private ComponentJpaRepository componentRepository;
    @Autowired private AssetJpaRepository assetRepository;
    @Autowired private AnonymousAccessJpaRepository anonymousAccessRepository;
    @Autowired private UserJpaRepository guestAccounts;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        enforced(true);
        List<RoleItem> privileges = Stream.of(Role.values())
                .flatMap(role -> role.privileges.stream().<RoleItem>map(name -> new Item(role.id(), name)))
                .toList();
        when(roleRepository.findAllPrivileges()).thenReturn(privileges);
        when(groupMemberRepository.findAll()).thenReturn(List.of());

        RepositoryEntity probe = repository(REPOSITORY_ID, REPOSITORY);
        RepositoryEntity other = repository(UUID.randomUUID(), OTHER);
        when(repositoryRepository.findAll()).thenReturn(List.of(probe, other));

        var component = new ComponentEntity();
        component.setRepositoryId(REPOSITORY_ID);
        when(componentRepository.findById(STORED_ID)).thenReturn(Optional.of(component));
        var asset = new AssetEntity();
        asset.setRepositoryId(REPOSITORY_ID);
        when(assetRepository.findById(STORED_ID)).thenReturn(Optional.of(asset));
    }

    @Test
    @DisplayName("every role on every endpoint gets what the inventory says")
    void matrix() throws Exception {
        List<Endpoint> endpoints = EndpointAuthorizationInventoryTest.enumerateEndpoints();
        assertThat(endpoints).hasSizeGreaterThan(100);
        List<String> wrong = new ArrayList<>();
        StringBuilder table = new StringBuilder("| Endpoint | Needs |");
        Arrays.stream(Role.values()).forEach(role -> table.append(' ').append(role).append(" |"));
        table.append("\n|---|---|").append("---|".repeat(Role.values().length)).append('\n');

        for (Endpoint endpoint : endpoints) {
            var entry = EndpointAuthorizationInventoryTest.entryFor(endpoint);
            assertThat(entry).as("%s is not in the inventory", endpoint.describe()).isNotNull();
            table.append("| %s | %s |".formatted(endpoint.describe(), entry.enforced()));
            for (Role role : Role.values()) {
                int expected = expectedStatus(role, entry.decision(), entry.enforced());
                int actual = send(role, endpoint.method(), path(endpoint)).getStatus();
                table.append(' ').append(actual == 404 ? "yes" : actual).append(" |");
                if (actual != expected) {
                    wrong.add("%s as %s: expected %d, was %d (%s, %s)".formatted(
                            endpoint.describe(), role, expected, actual, entry.decision(), entry.enforced()));
                }
            }
            table.append('\n');
        }

        Path report = Path.of("build/reports/repository-permissions.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, table);
        assertThat(wrong).isEmpty();
    }

    /** No controller answers in this test, so a request that the chain lets through ends with 404. */
    private static int expectedStatus(Role role, Decision decision, Enforced enforced) {
        boolean allowed = switch (enforced) {
            case UNCHANGED -> switch (decision) {
                case PUBLIC -> true;
                case ADMIN_ONLY -> role == Role.ADMINISTRATOR;
                default -> role.isAccount();
            };
            case FILTERED -> role.isAccount();
            default -> role.allowed.contains(enforced);
        };
        return allowed ? 404 : role.isAccount() ? 403 : 401;
    }

    /**
     * Spring MVC answers HEAD wherever it answers GET without that being a mapping of its own,
     * so the enumeration does not contain it.
     */
    @Test
    @DisplayName("HEAD is no way around a rule for GET")
    void head() throws Exception {
        for (Endpoint endpoint : EndpointAuthorizationInventoryTest.enumerateEndpoints()) {
            if (endpoint.method() != HttpMethod.GET || !endpoint.pattern().startsWith("/api/v1/")) {
                continue;
            }
            for (Role role : List.of(Role.NOBODY, Role.NO_ROLE, Role.READER_ELSEWHERE, Role.READER)) {
                if (send(role, HttpMethod.GET, path(endpoint)).getStatus() != 404) {
                    assertThat(send(role, HttpMethod.HEAD, path(endpoint)).getStatus())
                            .as("HEAD %s as %s", endpoint.pattern(), role)
                            .isNotEqualTo(404);
                }
            }
        }
    }

    @Test
    @DisplayName("the answer does not say whether a repository exists")
    void unknownRepository() throws Exception {
        for (String path : List.of("/repository/%s/file", "/api/v1/repositories/%s",
                "/api/v1/components?repository=%s", "/api/v1/assets?repository=%s")) {
            for (Role role : List.of(Role.NOBODY, Role.READER_ELSEWHERE)) {
                MockHttpServletResponse hidden = send(role, HttpMethod.GET, path.formatted(REPOSITORY));
                MockHttpServletResponse unknown = send(role, HttpMethod.GET, path.formatted("nothing"));

                assertThat(hidden.getStatus()).as(path).isIn(401, 403).isEqualTo(unknown.getStatus());
                assertThat(withoutTime(hidden, REPOSITORY)).as(path).isEqualTo(withoutTime(unknown, "nothing"));
            }
            assertThat(send(Role.READER, HttpMethod.GET, path.formatted("nothing")).getStatus())
                    .as("whoever may use repositories of any name learns that there is none: %s", path)
                    .isEqualTo(404);
        }
    }

    @Test
    @DisplayName("a refusal names the permission in the fields that Maven, npm, Docker and the web UI print")
    void refusal() throws Exception {
        String missing = "You do not have the permission 'add' for the repository 'probe', or it does not exist";

        var build = send(Role.READER, HttpMethod.PUT, "/repository/probe/file");
        assertThat(build.getHeader("Content-Type")).as("Maven compares it as a whole").isEqualTo("application/problem+json");
        assertThat(build.getContentAsString())
                .contains("\"detail\":\"" + missing, "\"error\":\"" + missing)
                .contains("\"errors\":[{")
                .contains("\"code\":\"DENIED\"");
        assertThat(send(Role.READER, HttpMethod.POST, "/api/v1/components/upload?repository=probe")
                        .getContentAsString())
                .contains("\"status\":403", "\"message\":\"" + missing);
        assertThat(send(Role.GUEST, HttpMethod.PUT, "/repository/probe/file").getHeader("WWW-Authenticate"))
                .startsWith("Basic");
    }

    @Test
    @DisplayName("who may read a group sees what its members hold, and cannot change it")
    void componentsOfAGroupMember() throws Exception {
        RepositoryEntity group = repositoryRepository.findByName(OTHER).orElseThrow();
        group.setType("GROUP");
        var membership = new GroupMemberEntity();
        membership.setGroupRepoId(group.getId());
        membership.setMemberRepoId(REPOSITORY_ID);
        when(groupMemberRepository.findAll()).thenReturn(List.of(membership));

        for (String stored : List.of("/api/v1/components/" + STORED_ID, "/api/v1/assets/" + STORED_ID)) {
            assertThat(send(Role.READER_ELSEWHERE, HttpMethod.GET, stored).getStatus()).as(stored).isEqualTo(404);
            assertThat(send(Role.PUBLISHER_ELSEWHERE_READER_HERE, HttpMethod.DELETE, stored).getStatus())
                    .as("delete through the group: %s", stored).isEqualTo(403);
            assertThat(send(Role.NO_ROLE, HttpMethod.GET, stored).getStatus()).as(stored).isEqualTo(403);
        }
        assertThat(send(Role.READER_ELSEWHERE, HttpMethod.GET, "/repository/probe/file").getStatus())
                .as("the member itself")
                .isEqualTo(403);
    }

    @Test
    @DisplayName("not enforced, roles make no difference")
    void notEnforced() throws Exception {
        enforced(false);

        assertThat(send(Role.NO_ROLE, HttpMethod.PUT, "/repository/probe/file").getStatus()).isEqualTo(404);
        assertThat(send(Role.NO_ROLE, HttpMethod.PUT, "/api/v1/repositories/probe").getStatus()).isEqualTo(404);
        assertThat(send(Role.EVERYTHING_IN_IT, HttpMethod.DELETE, "/api/v1/components/" + STORED_ID).getStatus())
                .isEqualTo(403);
        assertThat(send(Role.GUEST_OF_ANOTHER_REPOSITORY, HttpMethod.GET, "/repository/probe/file").getStatus())
                .isEqualTo(404);
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    /** The sampled path, about {@link #REPOSITORY} and something that is stored there. */
    private static String path(Endpoint endpoint) {
        String path = endpoint.samplePath();
        if (endpoint.pattern().equals("/api/v1/components/{id}") || endpoint.pattern().equals("/api/v1/assets/{id}")) {
            return path.replace(PATH_SAMPLE, STORED_ID.toString());
        }
        return path + "?repository=" + REPOSITORY;
    }

    private MockHttpServletResponse send(Role role, HttpMethod method, String url) throws Exception {
        guest(role.isAccount() || role == Role.NOBODY ? null : role);
        var request = MockMvcRequestBuilders.request(method, url);
        if (role.isAccount()) {
            request = request.with(user("somebody").roles(role.id()));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private static String withoutTime(MockHttpServletResponse response, String repository) throws Exception {
        return response.getContentAsString()
                .replaceAll("\"timestamp\":\"[^\"]*\"", "")
                .replace("'" + repository + "'", "''");
    }

    private void guest(Role role) {
        var settings = new AnonymousAccessSettingsEntity();
        settings.setEnabled(role != null);
        when(anonymousAccessRepository.findById(1)).thenReturn(Optional.of(settings));
        var account = new UserEntity();
        account.setRoles(role == null ? Set.of() : Set.of(role.id()));
        when(guestAccounts.findById(any())).thenReturn(Optional.of(account));
    }

    private void enforced(boolean enforced) {
        var settings = new RepositoryPermissionSettingsEntity();
        settings.setEnforced(enforced);
        when(settingsRepository.findById(1)).thenReturn(Optional.of(settings));
        accessData.forget(new AccessChangedEvent());
    }

    private RepositoryEntity repository(UUID id, String name) {
        var repository = new RepositoryEntity();
        repository.setId(id);
        repository.setName(name);
        repository.setFormat("raw");
        repository.setType("HOSTED");
        repository.setOnline(true);
        when(repositoryRepository.findById(id)).thenReturn(Optional.of(repository));
        when(repositoryRepository.findByName(name)).thenReturn(Optional.of(repository));
        return repository;
    }
}
