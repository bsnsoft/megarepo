package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.database.entity.AnonymousAccessSettingsEntity;
import de.bsnsoft.megarepo.database.repository.AnonymousAccessJpaRepository;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository.AccountActivity;
import de.bsnsoft.megarepo.security.rbac.RepositoryPermissionPreview.Loss;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RepositoryPermissionPreviewTest {

    private record Activity(String userId, String action, String repository) implements AccountActivity {

        @Override
        public String getUserId() {
            return userId;
        }

        @Override
        public String getAction() {
            return action;
        }

        @Override
        public String getRepository() {
            return repository;
        }

        @Override
        public long getRequests() {
            return 3;
        }

        @Override
        public Instant getLastAt() {
            return Instant.EPOCH;
        }
    }

    private final AccessFixture tables = new AccessFixture();
    private final AuditLogJpaRepository auditLog = mock(AuditLogJpaRepository.class);
    private final AnonymousAccessJpaRepository anonymousAccess = mock(AnonymousAccessJpaRepository.class);
    private final AnonymousAccessSettingsEntity guest = new AnonymousAccessSettingsEntity();
    private final AccessData accessData = tables.accessData();
    private final RepositoryPermissionPreview preview = new RepositoryPermissionPreview(
            auditLog, tables.userRepository, tables.repositoryRepository, anonymousAccess, accessData,
            new PrivilegeEvaluatorImpl(accessData));
    private final List<AccountActivity> activities = new ArrayList<>();

    @BeforeEach
    void setUp() {
        tables.enforced(false); // The preview is for exactly this case.
        tables.repository("releases", "maven2");
        tables.repository("files", "raw");
        tables.role("reader", "nx-repository-view-*-*-read");
        tables.role("adder", "nx-repository-view-*-*-read", "nx-repository-view-maven2-releases-add");
        tables.role("editor", "nx-repository-view-*-*-read", "nx-repository-view-maven2-releases-edit");
        tables.role("publisher", "nx-repository-view-*-*-add", "nx-repository-view-*-*-edit");
        tables.user("anonymous", "reader");
        when(anonymousAccess.findById(1)).thenReturn(Optional.of(guest));
        when(auditLog.summarizeActivitySince(any())).thenReturn(activities);
        when(auditLog.findOldestTimestamp()).thenReturn(Optional.of(Instant.EPOCH));
    }

    @Test
    @DisplayName("lists what an account has done and its roles do not allow, and nothing else")
    void losses() {
        tables.user("ci", "reader");
        tables.user("admin", "nx-admin");
        did("ci", "DOWNLOAD", "releases");
        did("ci", "UPLOAD", "releases");
        did("ci", "DELETE", "files");
        did("admin", "DELETE", "releases");

        assertThat(preview.preview().losses())
                .extracting(Loss::userId, Loss::repository, Loss::permission, Loss::certain, Loss::requests)
                .containsExactly(
                        tuple("ci", "files", RepositoryAction.DELETE, true, 3L),
                        tuple("ci", "releases", RepositoryAction.ADD, true, 3L));
    }

    @Test
    @DisplayName("with only one of add and edit, an upload may still be possible")
    void uncertain() {
        tables.user("adds", "adder");
        tables.user("edits", "editor");
        tables.user("both", "publisher");
        for (String user : List.of("adds", "edits", "both")) {
            did(user, "UPLOAD", "releases");
        }

        assertThat(preview.preview().losses())
                .extracting(Loss::userId, Loss::permission, Loss::certain)
                .containsExactly(
                        tuple("adds", RepositoryAction.EDIT, false), tuple("edits", RepositoryAction.ADD, false));
    }

    /** Until 0.12.0 the audit log called a HEAD request a download, and so it was in the preview. */
    @Test
    @DisplayName("who only asks whether a file is there needs the permission to read as well")
    void headRequests() {
        tables.withdraw("reader");
        tables.user("monitoring", "publisher");
        tables.user("gradle", "publisher");
        did("monitoring", "HEAD", "releases");
        did("gradle", "HEAD", "releases");
        did("gradle", "DOWNLOAD", "releases");
        did("anonymous", "HEAD", "releases");

        assertThat(preview.preview().losses())
                .extracting(Loss::userId, Loss::repository, Loss::permission, Loss::requests)
                .containsExactly(
                        tuple("anonymous", "releases", RepositoryAction.READ, 3L),
                        tuple("gradle", "releases", RepositoryAction.READ, 6L),
                        tuple("monitoring", "releases", RepositoryAction.READ, 3L));
    }

    @Test
    @DisplayName("the guest is judged by the roles it borrows, and only for downloads")
    void guest() {
        tables.withdraw("reader");
        did("anonymous", "DOWNLOAD", "releases");
        did("anonymous", "UPLOAD", "releases"); // from a version that allowed it

        assertThat(preview.preview().losses())
                .extracting(Loss::userId, Loss::guest, Loss::permission)
                .containsExactly(tuple("anonymous", true, RepositoryAction.READ));

        guest.setEnabled(false);
        assertThat(preview.preview().losses()).isEmpty();
    }

    @Test
    @DisplayName("who cannot do it today either is not listed")
    void nothingToLose() {
        tables.user("locked").setStatus("LOCKED");
        tables.user("ci");
        did("locked", "DOWNLOAD", "releases");
        did("deleted", "DOWNLOAD", "releases");
        did("ci", "DOWNLOAD", "a-repository-that-is-gone");

        assertThat(preview.preview().losses()).isEmpty();
    }

    @Test
    @DisplayName("says so if the audit log does not reach back 30 days")
    void shortAuditLog() {
        Instant oldest = Instant.now().minus(3, ChronoUnit.DAYS);
        assertThat(preview.preview().coveredSince()).isNull();

        when(auditLog.findOldestTimestamp()).thenReturn(Optional.of(oldest));

        assertThat(preview.preview().coveredSince()).isEqualTo(oldest);
        assertThat(preview.preview().since())
                .isCloseTo(Instant.now().minus(30, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
    }

    private void did(String userId, String action, String repository) {
        activities.add(new Activity(userId, action, repository));
    }
}
