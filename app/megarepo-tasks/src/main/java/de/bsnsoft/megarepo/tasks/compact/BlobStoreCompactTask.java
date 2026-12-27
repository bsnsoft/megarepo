package de.bsnsoft.megarepo.tasks.compact;

import de.bsnsoft.megarepo.repository.assets.BlobDeletions;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Deletes the blobs of artifacts that were deleted or replaced longer ago than the grace period. */
@Component
public class BlobStoreCompactTask {

    private static final Logger log = LoggerFactory.getLogger(BlobStoreCompactTask.class);
    private static final String TASK_TYPE = "blobstore.compact";

    private final BlobDeletions deletions;
    private final TaskRunner taskRunner;

    public BlobStoreCompactTask(BlobDeletions deletions, TaskRunner taskRunner) {
        this.deletions = deletions;
        this.taskRunner = taskRunner;
    }

    @PostConstruct
    void register() {
        taskRunner.registerHandler(TASK_TYPE, this::execute);
    }

    /** @throws IllegalStateException if a blob store reported an error; the others have been cleaned up by then */
    public void execute() {
        var purged = deletions.purge();
        log.info("Deleted {} blob(s) that no artifact uses any more, {} MB",
                purged.blobs(), Math.round(purged.bytes() / 1e6));
        if (purged.failed() > 0) {
            throw new IllegalStateException(purged.failed()
                    + " blob(s) could not be deleted, the log says why. The next run tries again.");
        }
    }
}
