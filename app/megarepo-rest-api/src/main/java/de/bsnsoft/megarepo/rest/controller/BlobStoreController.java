package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.ConflictException;
import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.security.SecretAttributes;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.RepositorySizes;
import de.bsnsoft.megarepo.rest.dto.blobstore.BlobStoreXO;
import de.bsnsoft.megarepo.rest.dto.blobstore.CreateFileBlobStoreRequest;
import de.bsnsoft.megarepo.rest.dto.blobstore.CreateS3BlobStoreRequest;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/v1/blobstores")
public class BlobStoreController {

    private static final Logger log = LoggerFactory.getLogger(BlobStoreController.class);

    private final BlobStoreJpaRepository blobStoreJpaRepository;
    private final RepositorySizes sizes;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final BlobStoreManager blobStoreManager;

    public BlobStoreController(
            BlobStoreJpaRepository blobStoreJpaRepository,
            RepositorySizes sizes,
            RepositoryJpaRepository repositoryJpaRepository,
            BlobStoreManager blobStoreManager) {
        this.blobStoreJpaRepository = blobStoreJpaRepository;
        this.sizes = sizes;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.blobStoreManager = blobStoreManager;
    }

    @GetMapping
    public ResponseEntity<List<BlobStoreXO>> list() {
        var current = sizes.current();
        var stores = blobStoreJpaRepository.findAll().stream()
                .map(store -> toXO(store, current))
                .toList();
        return ResponseEntity.ok(stores);
    }

    @PostMapping("/file")
    public ResponseEntity<BlobStoreXO> createFile(@Valid @RequestBody CreateFileBlobStoreRequest request) {
        if (blobStoreJpaRepository.existsById(request.name())) {
            throw new ValidationException("Blob store already exists: " + request.name());
        }

        var entity = new BlobStoreEntity();
        entity.setName(request.name());
        entity.setType("File");
        entity.setConfig(Map.of("path", request.path()));

        Instant now = Instant.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        var saved = blobStoreJpaRepository.save(entity);

        // Register in-memory so it is usable immediately (not just after restart)
        blobStoreManager.create(saved.getName(), BlobStoreType.FILE, new HashMap<>(saved.getConfig()));
        log.info("Created file blob store '{}' in {}",
                saved.getName(), blobStoreManager.directory(saved.getName()).orElse(null));

        return ResponseEntity.created(URI.create("/api/v1/blobstores/" + saved.getName()))
                .body(toXO(saved));
    }

    @PostMapping("/s3")
    public ResponseEntity<BlobStoreXO> createS3(@Valid @RequestBody CreateS3BlobStoreRequest request) {
        if (blobStoreJpaRepository.existsById(request.name())) {
            throw new ValidationException("Blob store already exists: " + request.name());
        }

        var entity = new BlobStoreEntity();
        entity.setName(request.name());
        entity.setType("S3");

        Map<String, Object> config = new HashMap<>();
        config.put("bucket", request.bucket());
        config.put("region", request.region());
        config.put("accessKeyId", request.accessKeyId());
        config.put("secretAccessKey", request.secretAccessKey());
        if (request.endpoint() != null && !request.endpoint().isBlank()) {
            config.put("endpoint", request.endpoint());
        }
        if (Boolean.FALSE.equals(request.useOutboundProxy())) {
            config.put("useOutboundProxy", false);
        }
        if (request.prefix() != null && !request.prefix().isBlank()) {
            config.put("prefix", request.prefix());
        }
        try {
            blobStoreManager.tryS3(config);
        } catch (RuntimeException e) {
            log.warn("The S3 blob store '{}' was not created, because its bucket cannot be used", request.name(), e);
            throw new ValidationException("The bucket '%s' cannot be used: %s".formatted(request.bucket(), e.getMessage()));
        }
        entity.setConfig(config);

        Instant now = Instant.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        var saved = blobStoreJpaRepository.save(entity);

        // Register in-memory so it is usable immediately (not just after restart)
        blobStoreManager.create(saved.getName(), BlobStoreType.S3, new HashMap<>(saved.getConfig()));
        log.info("Created S3 blob store '{}'", saved.getName());

        return ResponseEntity.created(URI.create("/api/v1/blobstores/" + saved.getName()))
                .body(toXO(saved));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<Void> delete(@PathVariable String name) {
        if (!blobStoreJpaRepository.existsById(name)) {
            throw new NotFoundException("Blob store not found: " + name);
        }
        List<String> repositories = repositoryJpaRepository.findByBlobStoreNameOrderByName(name).stream()
                .map(RepositoryEntity::getName)
                .toList();
        if (!repositories.isEmpty()) {
            throw new ConflictException("Blob store '%s' is used by %s. Delete these repositories first"
                    .formatted(name, String.join(", ", repositories)));
        }
        blobStoreJpaRepository.deleteById(name);
        blobStoreManager.delete(name);
        log.info("Deleted blob store '{}'", name);
        return ResponseEntity.noContent().build();
    }

    private BlobStoreXO toXO(BlobStoreEntity entity) {
        return toXO(entity, sizes.current());
    }

    private BlobStoreXO toXO(BlobStoreEntity entity, RepositorySizes.Sizes current) {
        List<RepositoryEntity> repositories = repositoryJpaRepository.findByBlobStoreNameOrderByName(entity.getName());
        var size = current.of(repositories.stream().map(RepositoryEntity::getId).toList());

        Optional<File> directory = blobStoreManager.directory(entity.getName())
                .map(Path::toFile)
                .filter(File::exists);

        return new BlobStoreXO(
                entity.getName(),
                entity.getType(),
                size.assets(),
                size.bytes(),
                directory.map(File::getUsableSpace).orElse(null),
                directory.map(File::getTotalSpace).orElse(null),
                repositories.stream().map(RepositoryEntity::getName).toList(),
                SecretAttributes.redact(entity.getConfig()));
    }
}
