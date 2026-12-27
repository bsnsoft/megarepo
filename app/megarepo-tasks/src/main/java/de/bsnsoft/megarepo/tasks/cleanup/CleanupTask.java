package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.repository.CleanupPolicyJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class CleanupTask {

    private static final Logger log = LoggerFactory.getLogger(CleanupTask.class);
    private static final String TASK_TYPE = "repository.cleanup";

    private final CleanupSelection selection;
    private final CleanupPolicyJpaRepository cleanupPolicyRepository;
    private final RepositoryJpaRepository repositoryRepository;
    private final AssetStore assetStore;
    private final CleanupAssignments assignments;
    private final TaskRunner taskRunner;

    public CleanupTask(
            CleanupSelection selection,
            CleanupPolicyJpaRepository cleanupPolicyRepository,
            RepositoryJpaRepository repositoryRepository,
            AssetStore assetStore,
            CleanupAssignments assignments,
            TaskRunner taskRunner) {
        this.selection = selection;
        this.cleanupPolicyRepository = cleanupPolicyRepository;
        this.repositoryRepository = repositoryRepository;
        this.assetStore = assetStore;
        this.assignments = assignments;
        this.taskRunner = taskRunner;
    }

    @PostConstruct
    void register() {
        taskRunner.registerHandler(TASK_TYPE, this::execute);
    }

    public void execute() {
        var policies = cleanupPolicyRepository.findAll();
        if (policies.isEmpty()) {
            log.info("No cleanup policies configured, skipping");
            return;
        }

        int totalDeleted = 0;
        int reposProcessed = 0;

        for (var policy : policies) {
            var unknown = CleanupPolicyEvaluator.unknownCriteria(policy.getCriteria());
            if (!unknown.isEmpty()) {
                log.warn("Cleanup policy '{}' has criteria this version does not know: {}. It deletes nothing.",
                        policy.getName(), unknown);
                continue;
            }
            var repoIds = assignments.repositoryIds(policy.getName());

            for (var repoId : repoIds) {
                if (!repositoryRepository.existsById(repoId)) {
                    continue;
                }
                reposProcessed++;
                totalDeleted += processRepository(repoId, policy);
            }
        }

        log.info("Cleanup complete: deleted {} assets from {} repositories", totalDeleted, reposProcessed);
    }

    private int processRepository(UUID repoId, CleanupPolicyEntity policy) {
        var deleted = new AtomicInteger();
        selection.forEachPage(repoId, policy, assets -> deleted.addAndGet(deleteAssets(assets)));
        return deleted.get();
    }

    private int deleteAssets(List<AssetEntity> assets) {
        var deleted = assetStore.deleteUnchanged(assets);
        selection.deleted(deleted);
        for (var asset : deleted) {
            log.debug("Deleted asset: {} (repo={})", asset.getPath(), asset.getRepositoryId());
        }
        return deleted.size();
    }
}
