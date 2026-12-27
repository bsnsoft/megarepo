package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * What a cleanup policy takes from a repository. The task deletes it and the preview shows it, so
 * the preview says what will happen.
 */
@Component
public class CleanupSelection {

    private static final Limit PAGE = Limit.of(500);

    private final CleanupPolicyEvaluator evaluator;
    private final AssetJpaRepository assets;
    private final ComponentJpaRepository components;

    public CleanupSelection(
            CleanupPolicyEvaluator evaluator, AssetJpaRepository assets, ComponentJpaRepository components) {
        this.evaluator = evaluator;
        this.assets = assets;
        this.components = components;
    }

    /**
     * Walks through the assets of the repository in the order of their paths. Each page starts after
     * the last path of the one before; with page numbers, every deletion would move the assets
     * behind it forward, and as many of them would be skipped.
     *
     * @param selected receives the assets the policy takes, page by page, and may delete them. Then
     *                 it has to say so to {@link #deleted}
     */
    public void forEachPage(UUID repositoryId, CleanupPolicyEntity policy, Consumer<List<AssetEntity>> selected) {
        var surplusVersions = evaluator.findSurplusVersions(policy, repositoryId, components);
        var page = assets.findByRepositoryIdOrderByPath(repositoryId, PAGE);
        while (!page.isEmpty()) {
            if (Thread.interrupted()) {
                throw new CancellationException("Cleanup was interrupted");
            }
            var matching = evaluator.evaluateForDeletion(policy, page, surplusVersions);
            if (!matching.isEmpty()) {
                selected.accept(matching);
            }
            page = assets.findNextByPath(repositoryId, page.getLast().getPath(), PAGE);
        }
    }

    /** @param gone assets of one repository */
    void deleted(List<AssetEntity> gone) {
        evaluator.deleted(gone);
    }
}
