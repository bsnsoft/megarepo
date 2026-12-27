package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.repository.assets.BlobStoreCheck;
import de.bsnsoft.megarepo.repository.assets.BlobStoreCheck.Finding;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * What the task "Check blob stores" has found last: files no artifact uses and artifacts without
 * their file. {@link MissingBlobController} lists the latter one by one.
 */
@RestController
@RequestMapping("/api/v1/admin/blob-store-checks")
public class BlobStoreCheckController {

    private final BlobStoreCheck blobStoreCheck;

    public BlobStoreCheckController(BlobStoreCheck blobStoreCheck) {
        this.blobStoreCheck = blobStoreCheck;
    }

    @GetMapping
    public List<Finding> list() {
        return blobStoreCheck.findings();
    }
}
