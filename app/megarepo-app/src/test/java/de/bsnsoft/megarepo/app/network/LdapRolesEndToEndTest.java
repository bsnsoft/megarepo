package de.bsnsoft.megarepo.app.network;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Names;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Standing;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService;
import de.bsnsoft.megarepo.security.ldap.LdapUserInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.naming.CommunicationException;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

/** Logins of directory accounts against a real database, with roles from their groups and by hand. */
@TestPropertySource(properties = "megarepo.security.ldap.password-check-interval=0")
class LdapRolesEndToEndTest extends HostedRepositoryTestBase {

    private static final String PASSWORD = "directory-password";
    private static final UUID SERVER = UUID.randomUUID();

    @MockitoBean
    private LdapAuthenticationService directory;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void nobodyHasSeveralAccounts() throws Exception {
        when(directory.namesOf(any(), any())).thenReturn(new Names(Set.of(), Set.of()));
    }

    @BeforeEach
    void createRole() {
        if (get("/api/v1/security/roles").body().contains("ci-developer")) {
            return;
        }
        Response created = postJson("/api/v1/security/roles", Map.of(
                "id", "ci-developer", "name", "ci-developer", "description", "", "privileges", List.of(), "roles", List.of()));
        assertThat(created.status()).as(created.body()).isLessThan(300);
    }

    /** @param groups {@code null} if groups are not mapped to roles */
    private void inDirectory(String user, Set<String> groups) {
        when(directory.authenticate(user, PASSWORD)).thenReturn(Optional.of(entry(user, groups)));
    }

    private static LdapUserInfo entry(String user, Set<String> groups) {
        return new LdapUserInfo(
                "uid=" + user + ",dc=example", List.of(user), "Jane Doe", user + "@example.com", groups, SERVER);
    }

    private static Standing standing(String user, Set<String> groups) {
        return new Standing(entry(user, groups), groups, SERVER, false);
    }

    private String login(String user, Set<String> groups) {
        inDirectory(user, groups);
        Response response = post("/api/v1/security/auth/login",
                "{\"username\": \"%s\", \"password\": \"%s\"}".formatted(user, PASSWORD), "Content-Type", "application/json");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json().path("token").asText();
    }

    private int as(String authorization, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url(path))).header("Authorization", authorization).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private Set<String> rolesOf(String user) {
        return new TreeSet<>(jdbc.queryForList("SELECT role_id FROM user_roles WHERE user_id = ?", String.class, user));
    }

    @Test
    @DisplayName("a group without a role of its name does not keep anybody from logging in")
    void groupWithoutRole() {
        login("newcomer", Set.of("Domain Users", "ci-developer"));
        assertThat(rolesOf("newcomer")).containsExactly("ci-developer");

        login("newcomer", Set.of("Domain Users"));
        assertThat(rolesOf("newcomer")).containsExactly("nx-viewer");
    }

    @Test
    @DisplayName("what the groups give, they take away; what somebody assigned by hand stays")
    void bothSides() {
        login("jdoe", Set.of("nx-admin"));
        assign("jdoe", "nx-admin", "ci-developer");
        login("jdoe", Set.of("nx-admin"));
        assertThat(rolesOf("jdoe")).containsExactly("ci-developer", "nx-admin");
        assertThat(user("jdoe").path("externalRoles")).extracting(JsonNode::asText).containsExactly("nx-admin");

        login("jdoe", Set.of("Domain Users"));
        assertThat(rolesOf("jdoe")).containsExactly("ci-developer", "nx-viewer");
        login("jdoe", Set.of("ci-developer"));
        assertThat(rolesOf("jdoe")).containsExactly("ci-developer");
        // Had by hand before the group gave it as well.
        login("jdoe", Set.of());
        assertThat(rolesOf("jdoe")).containsExactly("ci-developer");
    }

    @Test
    @DisplayName("a role that a group no longer gives is gone for running sessions as well, at once")
    void runningSession() throws Exception {
        String session = "Bearer " + login("leaver", Set.of("nx-admin"));
        assertThat(as(session, "/api/v1/security/roles")).isEqualTo(200);

        // The next login need not be one that issues a token: a build does not ask for any.
        inDirectory("leaver", Set.of());
        String build = "Basic " + Base64.getEncoder().encodeToString(("leaver:" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        assertThat(as(build, "/api/v1/repositories")).isEqualTo(200);

        assertThat(as(session, "/api/v1/security/roles")).isEqualTo(403);
        assertThat(as(session, "/api/v1/repositories")).as("still an account").isEqualTo(200);
    }

    /** @return the new token, or the status if there is none */
    private String renew(String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/security/auth/refresh")))
                .header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.noBody()).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200
                    ? new ObjectMapper().readTree(response.body()).path("token").asText()
                    : String.valueOf(response.statusCode());
        }
    }

    @Test
    @DisplayName("renewing a session asks for the groups, and takes a role away that they no longer give")
    void renewedSession() throws Exception {
        String token = login("sessions", Set.of("nx-admin", "ci-developer"));
        when(directory.lookUp("sessions", SERVER)).thenReturn(standing("sessions", Set.of("ci-developer")));

        String renewed = renew(token);

        assertThat(rolesOf("sessions")).containsExactly("ci-developer");
        for (String session : List.of(token, renewed)) {
            assertThat(as("Bearer " + session, "/api/v1/security/roles")).isEqualTo(403);
            assertThat(as("Bearer " + session, "/api/v1/repositories")).isEqualTo(200);
        }

        when(directory.lookUp("sessions", SERVER)).thenThrow(new CommunicationException("no route to host"));
        renewed = renew(renewed);
        assertThat(as("Bearer " + renewed, "/api/v1/repositories")).as("not reachable for a while").isEqualTo(200);
        assertThat(rolesOf("sessions")).as("no answer takes nothing away").containsExactly("ci-developer");

        doReturn(new Standing(null, Set.of(), SERVER, false)).when(directory).lookUp("sessions", SERVER);
        assertThat(renew(renewed)).as("not in the directory any more").isEqualTo("401");
        assertThat(rolesOf("sessions")).containsExactly("nx-viewer");
    }

    @Test
    @DisplayName("roles assigned by hand survive the renewal of a session")
    void renewedSessionWithRolesByHand() throws Exception {
        String token = login("by-hand", Set.of("nx-admin"));
        assign("by-hand", "nx-admin", "ci-developer");
        when(directory.lookUp("by-hand", SERVER)).thenReturn(standing("by-hand", Set.of()));
        renew(token);
        assertThat(rolesOf("by-hand")).containsExactly("ci-developer", "nx-viewer");

        when(directory.lookUp("by-hand", SERVER)).thenReturn(standing("by-hand", null));
        renew(token);
        assertThat(rolesOf("by-hand")).as("groups are not mapped").containsExactly("ci-developer", "nx-viewer");
    }

    @Test
    @DisplayName("a role taken away and given again by an administrator is one assigned by hand")
    void assignedAgain() {
        login("again", Set.of("ci-developer"));
        assign("again");
        assign("again", "ci-developer");
        login("again", Set.of());
        assertThat(rolesOf("again")).containsExactly("ci-developer");
    }

    @Test
    @DisplayName("without mapped groups the roles are what an administrator makes of them")
    void groupsNotMapped() {
        login("unmapped", null);
        assertThat(rolesOf("unmapped")).containsExactly("nx-viewer");
        assign("unmapped", "ci-developer");
        login("unmapped", null);
        assertThat(rolesOf("unmapped")).containsExactly("ci-developer");
    }

    @Test
    @DisplayName("switching the mapping off does not take away what the groups have given")
    void mappingSwitchedOff() {
        login("switched", Set.of("ci-developer"));
        login("switched", null);
        assertThat(rolesOf("switched")).containsExactly("ci-developer");
    }

    @Test
    @DisplayName("roles from before the update: what the groups explain follows them, everything else is kept")
    void afterTheUpdate() {
        login("veteran", Set.of("ci-developer"));
        assign("veteran", "ci-developer", "nx-admin");
        // As V26 leaves it behind.
        jdbc.update("DELETE FROM directory_roles WHERE user_id = 'veteran'");
        jdbc.update("INSERT INTO directory_roles SELECT user_id, role_id, FALSE FROM user_roles WHERE user_id = 'veteran'");
        assertThat(user("veteran").path("externalRoles")).isEmpty();

        login("veteran", Set.of("ci-developer"));
        assertThat(rolesOf("veteran")).containsExactly("ci-developer", "nx-admin");
        login("veteran", Set.of());
        assertThat(rolesOf("veteran")).containsExactly("nx-admin", "nx-viewer");
    }

    private void assign(String user, String... roles) {
        Response response = putJson("/api/v1/security/users/" + user, Map.of(
                "userId", user, "firstName", "Jane", "lastName", "Doe", "emailAddress", user + "@example.com",
                "password", "unused-password", "status", "ACTIVE", "roles", List.of(roles)));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
    }

    private JsonNode user(String name) {
        for (JsonNode user : get("/api/v1/security/users").json()) {
            if (name.equals(user.path("userId").asText())) {
                return user;
            }
        }
        throw new AssertionError("no user " + name);
    }
}
