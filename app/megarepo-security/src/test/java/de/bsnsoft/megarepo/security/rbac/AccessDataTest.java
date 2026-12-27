package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A download must not cost a query, and withdrawn access must be gone within a minute. */
class AccessDataTest {

    private final AccessFixture tables = new AccessFixture();
    private final AccessData accessData = tables.accessData();
    private final PrivilegeEvaluatorImpl evaluator = new PrivilegeEvaluatorImpl(accessData);

    @Test
    @DisplayName("nothing is kept for longer than half a minute")
    void maximumAge() {
        assertThat(AccessData.MAX_AGE).isLessThanOrEqualTo(Duration.ofSeconds(30));
    }

    @Test
    @DisplayName("after the first request, authorizing one takes no query")
    void noQueries() {
        tables.role("ci", "nx-repository-view-*-*-read");
        tables.user("deployer", "ci");
        tables.repository("releases", "maven2");
        authorize();
        clearInvocations(tables.settingsRepository, tables.roleRepository, tables.privilegeRepository,
                tables.userRepository, tables.repositoryRepository);

        for (int i = 0; i < 100; i++) {
            assertThat(authorize()).isTrue();
        }

        verifyNoInteractions(tables.settingsRepository, tables.roleRepository, tables.privilegeRepository,
                tables.userRepository, tables.repositoryRepository);
    }

    @Test
    @DisplayName("what another instance changes has an effect here once the data is too old")
    void changesElsewhere() {
        tables.role("ci", "nx-repository-view-*-*-read");
        tables.user("deployer", "ci");
        tables.repository("releases", "maven2");
        assertThat(authorize()).isTrue();

        tables.withdraw("ci");
        tables.deleteUser("deployer");
        tables.enforced(false);
        tables.pass(AccessData.MAX_AGE.minusSeconds(1));
        assertThat(authorize()).isTrue();
        assertThat(accessData.permissionsEnforced()).isTrue();

        tables.pass(Duration.ofSeconds(2));
        assertThat(evaluator.hasPermission(
                Set.of("ci"), PrivilegeType.REPOSITORY_VIEW, RepositoryAction.READ, "maven2", "releases")).isFalse();
        assertThat(accessData.account("deployer")).isEmpty();
        assertThat(accessData.permissionsEnforced()).isFalse();
    }

    @Test
    @DisplayName("what is changed on this instance has an effect at once")
    void changesHere() {
        tables.role("ci", "nx-repository-view-*-*-read");
        tables.user("deployer", "ci");
        assertThat(accessData.account("deployer")).isPresent();
        assertThat(accessData.permissionsEnforced()).isTrue();

        tables.deleteUser("deployer");
        tables.enforced(false);
        accessData.forget(new AccessChangedEvent());

        assertThat(accessData.account("deployer")).isEmpty();
        assertThat(accessData.permissionsEnforced()).isFalse();
    }

    @Test
    @DisplayName("a query that was running during a change does not bring the old state back")
    void changedWhileLoading() {
        var before = tables.user("deployer", "ci");
        tables.deleteUser("deployer");
        when(tables.userRepository.findById("deployer")).thenAnswer(call -> {
            accessData.forget(new AccessChangedEvent());
            return Optional.of(before);
        }).thenReturn(Optional.empty());

        assertThat(accessData.account("deployer")).as("asked before the change").isPresent();
        assertThat(accessData.account("deployer")).isEmpty();
    }

    @Test
    @DisplayName("a repository that does not exist yet is not remembered as missing")
    void newRepository() {
        assertThat(accessData.formatOf("releases")).isEmpty();
        tables.repository("releases", "maven2");

        assertThat(accessData.formatOf("releases")).contains("maven2");
        assertThat(accessData.formatOf("releases")).contains("maven2");
        verify(tables.repositoryRepository, times(2)).findByName("releases");
    }

    @Test
    @DisplayName("locked and disabled accounts are none")
    void unusableAccounts() {
        tables.user("locked").setStatus("LOCKED");
        tables.user("disabled").setStatus("DISABLED");
        tables.user("new").setStatus("CHANGE_PASSWORD");

        assertThat(accessData.account("locked")).isEmpty();
        assertThat(accessData.account("disabled")).isEmpty();
        assertThat(accessData.account("new")).isPresent();
    }

    @Test
    @DisplayName("without the setting, permissions are enforced")
    void missingSetting() {
        when(tables.settingsRepository.findById(1)).thenReturn(Optional.empty());

        assertThat(accessData.permissionsEnforced()).isTrue();
    }

    @Test
    @DisplayName("a database that cannot be read lets nobody in with old data")
    void databaseDown() {
        tables.user("deployer", "ci");
        assertThat(accessData.account("deployer")).isPresent();
        tables.pass(AccessData.MAX_AGE.plusSeconds(1));
        doThrow(new QueryTimeoutException("down")).when(tables.userRepository).findById("deployer");

        assertThatThrownBy(() -> accessData.account("deployer")).isInstanceOf(QueryTimeoutException.class);
    }

    private boolean authorize() {
        return accessData.permissionsEnforced()
                && evaluator.hasPermission(
                        accessData.account("deployer").orElseThrow().roles(),
                        PrivilegeType.REPOSITORY_VIEW,
                        RepositoryAction.READ,
                        accessData.formatOf("releases").orElse(null),
                        "releases");
    }
}
