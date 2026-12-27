package de.bsnsoft.megarepo.app.network;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService;
import de.bsnsoft.megarepo.security.ldap.LdapUserInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** Logins of directory accounts against a real database, with roles from their groups and by hand. */
class LdapRolesEndToEndTest extends HostedRepositoryTestBase {

    private static final String PASSWORD = "directory-password";

    @MockitoBean
    private LdapAuthenticationService directory;

    @Autowired
    private JdbcTemplate jdbc;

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
    private void login(String user, Set<String> groups) {
        when(directory.authenticate(user, PASSWORD)).thenReturn(Optional.of(
                new LdapUserInfo(user, "Jane Doe", user + "@example.com", groups)));
        Response response = post("/api/v1/security/auth/login",
                "{\"username\": \"%s\", \"password\": \"%s\"}".formatted(user, PASSWORD), "Content-Type", "application/json");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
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
        // As V28 leaves it behind.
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
