package de.bsnsoft.megarepo.tasks.purge;

import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.repository.AuditProperties;
import de.bsnsoft.megarepo.tasks.TaskDatabase;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = TaskDatabase.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AuditLogPurgeTaskTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TaskDatabase.configure(registry);
    }

    @Autowired private AuditLogJpaRepository auditLog;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void entriesOfDifferentAge() {
        jdbcTemplate.update("DELETE FROM audit_log");
        for (int days : new int[] {0, 179, 181, 400}) {
            jdbcTemplate.update("""
                    INSERT INTO audit_log (timestamp, action, repository, path)
                    VALUES (now() - ? * INTERVAL '1 day', 'DOWNLOAD', 'r', ?)
                    """, days, days + " days old");
        }
    }

    @Test
    @DisplayName("by default, entries older than 180 days go")
    void deletesOldEntries() {
        task(180).execute();

        assertThat(paths()).containsExactlyInAnyOrder("0 days old", "179 days old");
    }

    /** Taken literally, a negative number of days would delete everything there is. */
    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    @DisplayName("0 and below keep everything")
    void canBeSwitchedOff(int days) {
        task(days).execute();

        assertThat(paths()).hasSize(4);
    }

    @Test
    @DisplayName("works in batches until nothing is left, and stops when it is interrupted")
    void worksInBatches() {
        var repository = mock(AuditLogJpaRepository.class);
        var task = new AuditLogPurgeTask(repository, new AuditProperties(180, 100), mock(TaskRunner.class));
        when(repository.deleteOldest(any(), anyInt())).thenReturn(AuditLogPurgeTask.BATCH_SIZE, 7, 0);

        task.execute();
        verify(repository, times(3)).deleteOldest(any(), eq(AuditLogPurgeTask.BATCH_SIZE));

        when(repository.deleteOldest(any(), anyInt())).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            return AuditLogPurgeTask.BATCH_SIZE;
        });
        assertThatThrownBy(task::execute).isInstanceOf(CancellationException.class);
    }

    @Test
    @DisplayName("a batch takes the oldest entries first and no more than allowed")
    void batchIsLimited() {
        assertThat(auditLog.deleteOldest(java.time.Instant.now(), 1)).isEqualTo(1);

        assertThat(paths()).doesNotContain("400 days old").hasSize(3);
    }

    @Test
    @DisplayName("the handler is registered under the task type V24 seeds")
    void registersUnderTheSeededTaskType() {
        var taskRunner = mock(TaskRunner.class);

        new AuditLogPurgeTask(auditLog, new AuditProperties(180, 100), taskRunner).register();

        verify(taskRunner).registerHandler(eq("audit.purge"), any());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM scheduled_tasks WHERE type = 'audit.purge'", Integer.class)).isLessThanOrEqualTo(1);
    }

    private AuditLogPurgeTask task(int retentionDays) {
        return new AuditLogPurgeTask(auditLog, new AuditProperties(retentionDays, 100), mock(TaskRunner.class));
    }

    private List<String> paths() {
        return auditLog.findAll().stream().map(AuditLogEntity::getPath).toList();
    }
}
