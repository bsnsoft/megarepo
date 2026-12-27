package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.MissingBlobs;
import de.bsnsoft.megarepo.repository.MissingBlobs.MissingBlob;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Lists artifacts whose content, or part of it, is missing from the blob store. Reads only. */
@RestController
@RequestMapping("/api/v1/admin/missing-blobs")
public class MissingBlobController {

    private final MissingBlobs missingBlobs;
    private final RepositoryJpaRepository repositoryJpaRepository;

    public MissingBlobController(MissingBlobs missingBlobs, RepositoryJpaRepository repositoryJpaRepository) {
        this.missingBlobs = missingBlobs;
        this.repositoryJpaRepository = repositoryJpaRepository;
    }

    /**
     * @param checked           how many artifacts this response covers
     * @param continuationToken pass it to the next request; {@code null} when all are checked
     */
    public record MissingBlobsResponse(List<MissingBlob> items, int checked, String continuationToken) {}

    @GetMapping
    public MissingBlobsResponse list(
            @RequestParam(required = false) String repository,
            @RequestParam(required = false) String continuationToken) {
        UUID repositoryId = repository == null || repository.isBlank()
                ? null
                : repositoryJpaRepository
                        .findByName(repository)
                        .map(RepositoryEntity::getId)
                        .orElseThrow(() -> new NotFoundException("Repository not found: " + repository));
        MissingBlobs.Result result = missingBlobs.find(repositoryId, position(continuationToken));
        return new MissingBlobsResponse(
                result.missing(), result.checked(), result.next() == null ? null : result.next().toString());
    }

    private static UUID position(String continuationToken) {
        if (continuationToken == null || continuationToken.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(continuationToken);
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid continuationToken");
        }
    }
}
