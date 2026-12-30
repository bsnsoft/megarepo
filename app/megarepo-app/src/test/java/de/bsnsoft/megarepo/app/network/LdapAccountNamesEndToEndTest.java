package de.bsnsoft.megarepo.app.network;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Names;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Standing;
import de.bsnsoft.megarepo.security.ldap.LdapUserInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A directory that ignores case and spaces at the ends of a name, with the accounts it leads to in
 * a real database. Passwords are remembered, as they are by default.
 */
@ExtendWith(OutputCaptureExtension.class)
class LdapAccountNamesEndToEndTest extends HostedRepositoryTestBase {

    private static final String PASSWORD = "directory-password";
    private static final UUID SERVER = UUID.randomUUID();

    @MockitoBean
    private LdapAuthenticationService directory;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext application;

    @BeforeEach
    void answers() throws Exception {
        when(directory.authenticate(any(), eq(PASSWORD))).thenAnswer(call -> find(call.getArgument(0)));
        when(directory.lookUp(any(), any())).thenAnswer(call -> find(call.getArgument(0))
                .map(entry -> new Standing(entry, entry.groups(), SERVER, false))
                .orElse(new Standing(null, Set.of(), SERVER, false)));
        when(directory.namesOf(any(), any())).thenAnswer(call -> new Names(call.<Collection<String>>getArgument(1).stream()
                .filter(name -> find(name).equals(Optional.of(call.<LdapUserInfo>getArgument(0))))
                .collect(Collectors.toSet()), Set.of()));
    }

    /** Everybody is in it, and a member of a group that makes them an administrator. */
    private static Optional<LdapUserInfo> find(String name) {
        String own = name.strip().toLowerCase();
        return Optional.of(new LdapUserInfo(
                "uid=" + own + ",dc=example", List.of(own), "Jane Doe", own + "@example.com", Set.of("nx-admin"), SERVER));
    }

    private int build(String user, String password) {
        String login = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        return as("Basic " + login);
    }

    private int as(String authorization) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/security/roles")))
                .header("Authorization", authorization).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private String session(String user) {
        Response response = post("/api/v1/security/auth/login",
                "{\"username\": \"%s\", \"password\": \"%s\"}".formatted(user, PASSWORD), "Content-Type", "application/json");
        return response.status() == 200 ? response.json().path("token").asText() : String.valueOf(response.status());
    }

    /** As a version before 0.12.0 has made it. */
    private void oldAccount(String name) {
        jdbc.update("""
                INSERT INTO users (user_id, first_name, last_name, email, password_hash, status, source)
                VALUES (?, 'Jane', 'Doe', 'jane@example.com', '-', 'ACTIVE', 'ldap')""", name);
        jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, 'nx-viewer')", name);
    }

    private void setStatus(String user, String status) {
        Response response = putJson("/api/v1/security/users/" + user, Map.of(
                "userId", user, "firstName", "Jane", "lastName", "Doe", "emailAddress", "jane@example.com",
                "password", "unused-password", "status", status, "roles", List.of("nx-admin")));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
    }

    private List<String> accountsLike(String name) {
        return jdbc.queryForList(
                "SELECT user_id FROM users WHERE lower(trim(user_id)) = ? ORDER BY user_id COLLATE \"C\"", String.class, name);
    }

    private JsonNode user(String name) {
        for (JsonNode user : get("/api/v1/security/users").json()) {
            if (name.equals(user.path("userId").asText())) {
                return user;
            }
        }
        throw new AssertionError("no user " + name);
    }

    @Test
    @DisplayName("a disabled LDAP account cannot be used under another spelling, and that makes no new account")
    void disabled() {
        assertThat(build("mallory", PASSWORD)).isEqualTo(200);
        assertThat(build("Mallory", PASSWORD)).as("the same account").isEqualTo(200);
        assertThat(accountsLike("mallory")).containsExactly("mallory");

        setStatus("mallory", "DISABLED");

        for (String spelling : List.of("mallory", "Mallory", "MALLORY", " mallory", "mallory ")) {
            assertThat(build(spelling, PASSWORD)).as(spelling).isEqualTo(401);
            assertThat(session(spelling)).as(spelling).isEqualTo("401");
        }
        assertThat(accountsLike("mallory")).containsExactly("mallory");
    }

    @Test
    @DisplayName("if one of several accounts is locked, sessions and remembered passwords of the others end at once")
    void severalAccounts(CapturedOutput output) {
        oldAccount("undine");
        oldAccount("Undine");
        String token = session("Undine");
        assertThat(as("Bearer " + token)).isEqualTo(200);
        assertThat(build("Undine", PASSWORD)).isEqualTo(200);
        assertThat(user("Undine").path("sameNameAs")).extracting(JsonNode::asText).containsExactly("undine");
        assertThat(user("admin").path("sameNameAs")).isEmpty();

        setStatus("undine", "LOCKED");

        assertThat(as("Bearer " + token)).isEqualTo(401);
        assertThat(build("Undine", PASSWORD)).isEqualTo(401);
        assertThat(build("UNDINE", PASSWORD)).isEqualTo(401);
        assertThat(output).contains("'Undine' cannot be used: it is the same person in the directory as the account "
                + "'undine', which is LOCKED");
        assertThat(user("Undine").path("status").asText()).as("nobody has touched it").isEqualTo("ACTIVE");
        application.publishEvent(new ApplicationReadyEvent(
                mock(org.springframework.boot.SpringApplication.class), null, null, Duration.ZERO));
        assertThat(output).contains("'Undine' (ACTIVE)", "'undine' (LOCKED)", "differ only in what most directories ignore");

        setStatus("undine", "ACTIVE");
        assertThat(as("Bearer " + token)).as("a session that has ended does not come back").isEqualTo(401);
        assertThat(build("Undine", PASSWORD)).isEqualTo(200);
    }

    @Test
    @DisplayName("an address where an LDAP account is known is not known for the local account that is called like it")
    void knownAddresses() {
        oldAccount("Admin");
        assertThat(build("Admin", PASSWORD)).as("beside the local account").isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT DISTINCT user_id FROM known_logins WHERE lower(user_id) = 'admin'", String.class))
                .contains("Admin");
        jdbc.update("DELETE FROM known_logins WHERE user_id = 'admin'");
        // On an instance that does not remember anything yet, the local account has never been here.
        assertThat(isKnown("admin")).isFalse();
        assertThat(isKnown("Admin")).isTrue();
        assertThat(isKnown("ADMIN")).as("leads to the LDAP account").isTrue();
        assertThat(isKnown("nemo")).isFalse();
    }

    private boolean isKnown(String name) {
        try {
            Class<?> type = Class.forName("de.bsnsoft.megarepo.security.auth.ratelimit.KnownLogins");
            var isKnown = type.getDeclaredMethod("isKnown", String.class, String.class);
            isKnown.setAccessible(true);
            String address = jdbc.queryForList("SELECT address FROM known_logins WHERE user_id = 'Admin'", String.class).getFirst();
            return (boolean) isKnown.invoke(type.getConstructor(JdbcTemplate.class).newInstance(jdbc), name, address);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    @DisplayName("a deleted LDAP account comes back at the next login, without the roles assigned by hand")
    void deleted() {
        assertThat(build("phoenix", PASSWORD)).isEqualTo(200);
        jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES ('phoenix', 'nx-publisher')");
        String token = session("phoenix");
        assertThat(delete("/api/v1/security/users/phoenix").status()).isEqualTo(204);
        assertThat(as("Bearer " + token)).isEqualTo(401);

        assertThat(build("Phoenix", PASSWORD)).isEqualTo(200);
        assertThat(user("phoenix").path("roles")).extracting(JsonNode::asText).containsExactly("nx-admin");
        assertThat(as("Bearer " + token)).as("the old session").isEqualTo(401);
    }
}
