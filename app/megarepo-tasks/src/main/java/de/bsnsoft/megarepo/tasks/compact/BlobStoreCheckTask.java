package de.bsnsoft.megarepo.tasks.compact;

import de.bsnsoft.megarepo.repository.assets.BlobStoreCheck;
import de.bsnsoft.megarepo.tasks.TaskRunner;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/** Compares the files in the blob stores with the artifacts in the database, see {@link BlobStoreCheck}. */
@Component
public class BlobStoreCheckTask {

    private static final String TASK_TYPE = "blobstore.check";

    private final BlobStoreCheck check;
    private final TaskRunner taskRunner;

    public BlobStoreCheckTask(BlobStoreCheck check, TaskRunner taskRunner) {
        this.check = check;
        this.taskRunner = taskRunner;
    }

    @PostConstruct
    void register() {
        taskRunner.registerHandler(TASK_TYPE, check::run);
    }
}
