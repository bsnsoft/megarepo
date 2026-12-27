package de.bsnsoft.megarepo.app.setup;

import de.bsnsoft.megarepo.core.repository.WritePolicy;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories.Location;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class FirstRunSetup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FirstRunSetup.class);

    private static final String BLOB_STORE_PATH_PREFIX = "data/blobs/";

    /** Set by every Compose file before 0.11.0. Nothing ever stored files there. */
    private static final String REMOVED_SETTING = "megarepo.blob-stores.default-path";

    /** Enough to tell a directory in use from an old copy of it. */
    private static final int BLOBS_TO_LOOK_FOR = 200;

    private final BlobStoreManager blobStoreManager;
    private final BlobStoreDirectories blobStoreDirectories;
    private final BlobStoreJpaRepository blobStoreJpaRepository;
    private final AssetJpaRepository assetJpaRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final GroupMemberJpaRepository groupMemberJpaRepository;
    private final ServletWebServerApplicationContext webServerContext;
    private final Environment environment;

    public FirstRunSetup(
            BlobStoreManager blobStoreManager,
            BlobStoreDirectories blobStoreDirectories,
            BlobStoreJpaRepository blobStoreJpaRepository,
            AssetJpaRepository assetJpaRepository,
            RepositoryJpaRepository repositoryJpaRepository,
            GroupMemberJpaRepository groupMemberJpaRepository,
            ServletWebServerApplicationContext webServerContext,
            Environment environment) {
        this.blobStoreManager = blobStoreManager;
        this.blobStoreDirectories = blobStoreDirectories;
        this.blobStoreJpaRepository = blobStoreJpaRepository;
        this.assetJpaRepository = assetJpaRepository;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.groupMemberJpaRepository = groupMemberJpaRepository;
        this.webServerContext = webServerContext;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        initializeBlobStores();
        warnAboutRemovedSetting();
        initializeDefaultRepositories();

        int port = webServerContext.getWebServer().getPort();
        log.info("MegaRepo started on port {}", port);
    }

    private void initializeBlobStores() {
        List<BlobStoreEntity> entities = blobStoreJpaRepository.findAll();
        log.info("Initializing {} blob store(s) from database, data directory {}",
                entities.size(), blobStoreDirectories.dataDirectory());

        createDataDirectory();

        List<String> elsewhere = new ArrayList<>();
        for (BlobStoreEntity entity : entities) {
            String name = entity.getName();
            try {
                BlobStoreType type = BlobStoreType.valueOf(entity.getType().toUpperCase());
                Map<String, Object> config = new HashMap<>(entity.getConfig());
                if (type == BlobStoreType.FILE) {
                    Location location = blobStoreDirectories.locate(
                            (String) config.get("path"), () -> newestBlobIds(name, BLOBS_TO_LOOK_FOR));
                    config.put("path", location.path().toString());
                    if (location.isElsewhere()) {
                        elsewhere.add("%n  %s: %s instead of %s".formatted(name, location.path(), location.expected()));
                    }
                }
                blobStoreManager.create(name, type, config);
                log.info("Initialized blob store '{}' (type={}{})", name, entity.getType(),
                        blobStoreManager.directory(name).map(directory -> ", directory=" + directory).orElse(""));
                warnIfFilesAreMissing(name);
            } catch (Exception e) {
                log.error("Failed to initialize blob store '{}': {}", name, e.getMessage(), e);
            }
        }
        if (!elsewhere.isEmpty()) {
            log.warn("""
                    {} blob store(s) are not in the data directory {}, but in the working directory, where \
                    versions before 0.11.0 put them. They are used where they are, nothing is lost. Include \
                    them in your backup. To move them, stop MegaRepo and move the directories:{}""",
                    elsewhere.size(), blobStoreDirectories.dataDirectory(), String.join("", elsewhere));
        }
    }

    /** It may not exist yet if all blob stores are elsewhere, and the health check looks at it. */
    private void createDataDirectory() {
        Path directory = blobStoreDirectories.dataDirectory();
        try {
            if (!Files.isDirectory(directory)) {
                Files.createDirectories(directory);
            }
        } catch (IOException e) {
            log.error("Cannot create the data directory {} (megarepo.data-directory): {}", directory, e.toString());
        }
    }

    private void warnAboutRemovedSetting() {
        String configured = environment.getProperty(REMOVED_SETTING, "");
        blobStoreManager.directory("default")
                .filter(directory -> !configured.isBlank())
                .filter(directory -> !directory.equals(Path.of(configured).toAbsolutePath().normalize()))
                .ifPresent(directory -> log.warn(
                        "{} is set to {}, but has no effect. The files of blob store 'default' are in {}. "
                                + "Remove the setting; megarepo.data-directory decides about the place.",
                        REMOVED_SETTING, configured, directory));
    }

    /** The usual reasons are another working directory, or a restored database without its files. */
    private void warnIfFilesAreMissing(String blobStore) {
        blobStoreManager.directory(blobStore)
                .filter(directory -> !BlobStoreDirectories.hasBlobs(directory))
                .filter(directory -> !newestBlobIds(blobStore, 1).isEmpty())
                .ifPresent(directory -> log.warn(
                        "Blob store '{}' is empty, but the database lists artifacts in it, which cannot be "
                                + "downloaded. Expected the files in {}. Check megarepo.data-directory and the "
                                + "volume mounted there.",
                        blobStore, directory));
    }

    private List<String> newestBlobIds(String blobStore, int limit) {
        return assetJpaRepository.findNewestBlobRefs(blobStore, Limit.of(limit)).stream()
                .map(BlobRef::parse)
                .filter(ref -> ref.blobStoreName().equals(blobStore))
                .map(BlobRef::blobId)
                .toList();
    }

    private void initializeDefaultRepositories() {
        if (repositoryJpaRepository.count() > 0) {
            return;
        }

        log.info("No repositories found — creating default repositories");

        // In every group the hosted repositories come first: whoever publishes a package
        // under the name of an internal one to a public registry must not get it served
        // from here. See GroupMemberOrderCheck.

        // Maven — note: the registered format key is "maven2" (Sonatype-Nexus
        // convention), NOT "maven". Must match MavenFormatPlugin.getFormat() and
        // repo-presets/default.yml; otherwise FormatRegistry.getPlugin() throws
        // UnsupportedFormatException at request time.
        createHostedRepo("maven-releases", "maven2");
        createHostedRepo("maven-snapshots", "maven2", WritePolicy.ALLOW);
        createProxyRepo("maven-central", "maven2", "https://repo1.maven.org/maven2/");
        createGroupRepo("maven-public", "maven2", List.of("maven-releases", "maven-snapshots", "maven-central"));

        // npm
        createHostedRepo("npm-hosted", "npm");
        createProxyRepo("npm-proxy", "npm", "https://registry.npmjs.org/");
        createGroupRepo("npm-public", "npm", List.of("npm-hosted", "npm-proxy"));

        // PyPI
        createHostedRepo("pypi-hosted", "pypi");
        createProxyRepo("pypi-proxy", "pypi", "https://pypi.org/simple/");
        createGroupRepo("pypi-public", "pypi", List.of("pypi-hosted", "pypi-proxy"));

        // NuGet — the proxy remoteUrl is the upstream V3 service index itself
        createHostedRepo("nuget-hosted", "nuget");
        createProxyRepo("nuget-proxy", "nuget", "https://api.nuget.org/v3/index.json");
        createGroupRepo("nuget-public", "nuget", List.of("nuget-hosted", "nuget-proxy"));

        // Raw
        createHostedRepo("raw-hosted", "raw");

        // Docker
        createHostedRepo("docker-hosted", "docker");
        createProxyRepo("docker-hub-proxy", "docker", "https://registry-1.docker.io/");
        createGroupRepo("docker-public", "docker", List.of("docker-hosted", "docker-hub-proxy"));

        log.info("Default repository setup complete");
    }

    private RepositoryEntity createRepo(String name, String format, String type, Map<String, Object> attributes) {
        String blobStoreName = ensureBlobStoreExists(name);

        var entity = new RepositoryEntity();
        entity.setName(name);
        entity.setFormat(format);
        entity.setType(type);
        entity.setOnline(true);
        entity.setBlobStoreName(blobStoreName);
        entity.setAttributes(attributes);

        Instant now = Instant.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);

        var saved = repositoryJpaRepository.save(entity);
        log.info("Created default repository: {} ({}/{})", name, format, type);
        return saved;
    }

    private String ensureBlobStoreExists(String repoName) {
        Optional<BlobStoreEntity> existing = blobStoreJpaRepository.findById(repoName);
        if (existing.isPresent()) {
            return repoName;
        }

        var blobEntity = new BlobStoreEntity();
        blobEntity.setName(repoName);
        blobEntity.setType("File");
        blobEntity.setConfig(Map.of("path", BLOB_STORE_PATH_PREFIX + repoName));

        Instant now = Instant.now();
        blobEntity.setCreatedAt(now);
        blobEntity.setUpdatedAt(now);

        blobStoreJpaRepository.save(blobEntity);
        blobStoreManager.create(repoName, BlobStoreType.FILE, new HashMap<>(blobEntity.getConfig()));
        log.info("Auto-created blob store '{}' for repository in {}",
                repoName, blobStoreManager.directory(repoName).orElseThrow());

        return repoName;
    }

    private void createHostedRepo(String name, String format) {
        createHostedRepo(name, format, WritePolicy.defaultFor(format, Map.of()));
    }

    private void createHostedRepo(String name, String format, WritePolicy writePolicy) {
        createRepo(name, format, "HOSTED", writePolicy.storeIn(Map.of()));
    }

    private void createProxyRepo(String name, String format, String remoteUrl) {
        createRepo(name, format, "PROXY", Map.of("proxy", Map.of("remoteUrl", remoteUrl)));
    }

    private void createGroupRepo(String name, String format, List<String> memberNames) {
        var entity = createRepo(name, format, "GROUP", Map.of("group", Map.of("memberNames", memberNames)));
        wireGroupMembers(entity, memberNames);
    }

    private void wireGroupMembers(RepositoryEntity groupEntity, List<String> memberNames) {
        for (int i = 0; i < memberNames.size(); i++) {
            String memberName = memberNames.get(i);
            var memberRepo = repositoryJpaRepository.findByName(memberName);
            if (memberRepo.isPresent()) {
                var member = new GroupMemberEntity();
                member.setGroupRepoId(groupEntity.getId());
                member.setMemberRepoId(memberRepo.get().getId());
                member.setSortOrder(i);
                groupMemberJpaRepository.save(member);
            }
        }
    }
}
