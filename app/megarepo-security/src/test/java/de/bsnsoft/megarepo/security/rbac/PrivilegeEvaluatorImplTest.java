package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static de.bsnsoft.megarepo.core.security.PrivilegeType.REPOSITORY_ADMIN;
import static de.bsnsoft.megarepo.core.security.PrivilegeType.REPOSITORY_VIEW;
import static org.assertj.core.api.Assertions.assertThat;

/** What the privileges of a role allow, written as Nexus writes them. */
class PrivilegeEvaluatorImplTest {

    private final AccessFixture tables = new AccessFixture();
    private final PrivilegeEvaluatorImpl evaluator = new PrivilegeEvaluatorImpl(tables.accessData());

    /** The question is always about the action on the Maven repository {@code team-a-releases}. */
    @ParameterizedTest(name = "{0}: {1} is {2}")
    @CsvSource({
        "nx-repository-view-maven2-team-a-releases-read, read, true",
        "nx-repository-view-maven2-team-a-releases-read, browse, false",
        "nx-repository-view-maven2-team-a-releases-read, add, false",
        "nx-repository-view-maven2-team-a-releases-*, delete, true",
        "nx-repository-view-maven2-team-a-read, read, false",
        "nx-repository-view-maven2-releases-read, read, false",
        "nx-repository-view-npm-team-a-releases-read, read, false",
        "nx-repository-view-maven2-*-edit, edit, true",
        "nx-repository-view-maven2-*-edit, add, false",
        "nx-repository-view-*-*-browse, browse, true",
        "nx-repository-view-*-*-*, delete, true",
        "nx-repository-view-*-team-a-releases-add, add, true",
        // What people write; the format is called maven2.
        "nx-repository-view-maven-team-a-releases-read, read, true",
        // The settings of a repository are not its content.
        "nx-repository-admin-*-*-*, read, false",
        "nx-repository-admin-maven2-team-a-releases-read, read, false",
        "nx-repository-view-maven2-team-a-releases-write, add, false",
        "maven-deploy, add, false",
        "nx-users-all, read, false",
    })
    void privilegesByName(String privilege, String action, boolean expected) {
        tables.role("team", privilege);

        assertThat(view("team", action)).isEqualTo(expected);
    }

    @Test
    @DisplayName("privileges for settings and for content do not imply each other")
    void adminAndViewAreSeparate() {
        tables.role("settings", "nx-repository-admin-maven2-team-a-releases-edit");
        tables.role("content", "nx-repository-view-*-*-*");

        assertThat(may(REPOSITORY_ADMIN, "settings", "edit")).isTrue();
        assertThat(may(REPOSITORY_ADMIN, "settings", "delete")).isFalse();
        assertThat(may(REPOSITORY_VIEW, "settings", "edit")).isFalse();
        assertThat(may(REPOSITORY_ADMIN, "content", "edit")).isFalse();
    }

    /** As V2 seeds them. */
    @Test
    @DisplayName("a described privilege is read by its type: one for users is not one for repositories")
    void describedPrivileges() {
        tables.privilege("nx-all", "wildcard", Map.of("pattern", "nexus:*"));
        tables.privilege("nx-users-all", "application", Map.of("domain", "users", "actions", "*"));
        tables.privilege("nx-repository-admin-*-*-*", "repository-admin",
                Map.of("format", "*", "repository", "*", "actions", "*"));
        tables.privilege("releases", "repository-view",
                Map.of("format", "maven2", "repository", "team-a-releases", "actions", "read, browse"));
        tables.privilege("releases-as-list", "repository-view",
                Map.of("format", "maven2", "repository", "team-a-releases", "actions", List.of("READ", "ADD")));
        tables.role("everything", "nx-all");
        tables.role("users", "nx-users-all");
        tables.role("settings", "nx-repository-admin-*-*-*");
        tables.role("reader", "releases");
        tables.role("list", "releases-as-list");

        assertThat(view("everything", "delete")).isTrue();
        assertThat(may(REPOSITORY_ADMIN, "everything", "delete")).isTrue();
        assertThat(view("users", "read")).isFalse();
        assertThat(may(REPOSITORY_ADMIN, "users", "read")).isFalse();
        assertThat(view("settings", "read")).isFalse();
        assertThat(may(REPOSITORY_ADMIN, "settings", "delete")).isTrue();
        assertThat(view("reader", "read")).isTrue();
        assertThat(view("reader", "browse")).isTrue();
        assertThat(view("reader", "add")).isFalse();
        assertThat(view("list", "add")).isTrue();
        assertThat(view("list", "browse")).isFalse();
    }

    @ParameterizedTest(name = "{0}: {1} is {2}")
    @CsvSource(delimiter = '|', value = {
        "nexus:repository-view:maven2:team-a-releases:read,browse | read | true",
        "nexus:repository-view:maven2:team-a-releases:read,browse | add | false",
        "nexus:repository-view:maven2,npm:*:add | add | true",
        "nexus:repository-view:maven2 | delete | true",
        "nexus:repository-view:npm | read | false",
        "nexus:repository-admin:*:*:* | read | false",
        "nexus:users:* | read | false",
        "* | read | true",
    })
    void wildcardPatterns(String pattern, String action, boolean expected) {
        tables.privilege("custom", "wildcard", Map.of("pattern", pattern));
        tables.role("team", "custom");

        assertThat(view("team", action)).isEqualTo(expected);
    }

    @Test
    @DisplayName("nested roles count, at any depth and in circles")
    void nestedRoles() {
        tables.role("reader", "nx-repository-view-*-*-read");
        tables.nest("lead", "developer");
        tables.nest("developer", "reader");
        tables.nest("reader", "lead");

        assertThat(view("lead", "read")).isTrue();
        assertThat(view("lead", "add")).isFalse();
    }

    @Test
    @DisplayName("nx-admin may do everything, whatever is stored for it")
    void administrator() {
        assertThat(view("nx-admin", "delete")).isTrue();
        assertThat(may(REPOSITORY_ADMIN, "nx-admin", "delete")).isTrue();
    }

    @Test
    @DisplayName("no role and unknown roles allow nothing")
    void nothing() {
        assertThat(evaluator.hasPermission(Set.of(), REPOSITORY_VIEW, RepositoryAction.READ, "raw", "files")).isFalse();
        assertThat(view("gone", "read")).isFalse();
    }

    @Test
    @DisplayName("for a repository that does not exist, only privileges for all formats count")
    void unknownRepository() {
        tables.role("maven", "nx-repository-view-maven2-*-read");
        tables.role("all", "nx-repository-view-*-*-read");

        assertThat(evaluator.hasPermission(Set.of("maven"), REPOSITORY_VIEW, RepositoryAction.READ, null, "x")).isFalse();
        assertThat(evaluator.hasPermission(Set.of("all"), REPOSITORY_VIEW, RepositoryAction.READ, null, "x")).isTrue();
    }

    @Test
    void permissionSomewhere() {
        tables.role("one", "nx-repository-admin-npm-packages-add");

        assertThat(evaluator.hasPermissionSomewhere(Set.of("one"), REPOSITORY_ADMIN, RepositoryAction.ADD)).isTrue();
        assertThat(evaluator.hasPermissionSomewhere(Set.of("one"), REPOSITORY_ADMIN, RepositoryAction.EDIT)).isFalse();
        assertThat(evaluator.hasPermissionSomewhere(Set.of("one"), REPOSITORY_VIEW, RepositoryAction.ADD)).isFalse();
    }

    private boolean view(String role, String action) {
        return may(REPOSITORY_VIEW, role, action);
    }

    private boolean may(PrivilegeType type, String role, String action) {
        return evaluator.hasPermission(
                Set.of(role), type, RepositoryAction.valueOf(action.toUpperCase(Locale.ROOT)),
                "maven2", "team-a-releases");
    }
}
