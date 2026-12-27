package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.CleanupPolicyJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.UnreferencedBlobs;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;

@Component
public class CleanupTask {

    private static final Logger log = LoggerFactory.getLogger(CleanupTask.class);
    private static final String TASK_TYPE = "repository.cleanup";
    private static final Limit PAGE = Limit.of(500);

    private final CleanupPolicyEvaluator evaluator;
    private final CleanupPolicyJpaRepository cleanupPolicyRepository;
    private final AssetJpaRepository assetRepository;
    private final ComponentJpaRepository componentRepository;
    private final RepositoryJpaRepository repositoryRepository;
    private final UnreferencedBlobs unreferencedBlobs;
    private final TransactionTemplate transactionTemplate;
    private final CleanupAssignments assignments;
    private final TaskRunner taskRunner;

    public CleanupTask(
            CleanupPolicyEvaluator evaluator,
            CleanupPolicyJpaRepository cleanupPolicyRepository,
            AssetJpaRepository assetRepository,
            ComponentJpaRepository componentRepository,
            RepositoryJpaRepository repositoryRepository,
            UnreferencedBlobs unreferencedBlobs,
            TransactionTemplate transactionTemplate,
            CleanupAssignments assignments,
            TaskRunner taskRunner) {
        this.evaluator = evaluator;
        this.cleanupPolicyRepository = cleanupPolicyRepository;
        this.assetRepository = assetRepository;
        this.componentRepository = componentRepository;
        this.repositoryRepository = repositoryRepository;
        this.unreferencedBlobs = unreferencedBlobs;
        this.transactionTemplate = transactionTemplate;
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

    /**
     * Walks through the assets of the repository in path order. Each page starts after the
     * last path of the one before; with page numbers, every deletion would move the assets
     * behind it forward, and as many of them would be skipped.
     */
    private int processRepository(UUID repoId, CleanupPolicyEntity policy) {
        var surplusVersions = evaluator.findSurplusVersions(policy, repoId, componentRepository);
        int deleted = 0;

        var page = assetRepository.findByRepositoryIdOrderByPath(repoId, PAGE);
        while (!page.isEmpty()) {
            if (Thread.interrupted()) {
                throw new CancellationException("Cleanup was interrupted");
            }
            deleted += deleteAssets(evaluator.evaluateForDeletion(policy, page, surplusVersions));
            page = assetRepository.findNextByPath(repoId, page.getLast().getPath(), PAGE);
        }

        return deleted;
    }

    /**
     * Deletes the rows in one transaction, and the content once that is committed. The other
     * way round, a crash in between would leave assets without their content.
     */
    private int deleteAssets(List<AssetEntity> assets) {
        if (assets.isEmpty()) {
            return 0;
        }
        var deleted = transactionTemplate.execute(status -> assets.stream()
                .filter(asset -> assetRepository.deleteIfUnchanged(
                                asset.getId(), asset.getBlobRef(), asset.getUpdatedAt()) == 1)
                .toList());

        for (var asset : deleted) {
            unreferencedBlobs.delete(asset.getBlobRef());
            log.debug("Deleted asset: {} (repo={})", asset.getPath(), asset.getRepositoryId());
        }
        return deleted.size();
    }
}
