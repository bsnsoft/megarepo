package de.bsnsoft.megarepo.app.setup;

import de.bsnsoft.megarepo.core.repository.WritePolicy;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.database.entity.BlobStoreEntity;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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

    /** For {@code pg_advisory_xact_lock}. Any number, as long as nothing else uses it. */
    private static final long FIRST_RUN_LOCK = 0x6D65_6761_7265_706FL; // "megarepo"

    private final BlobStoreSettings blobStoreSettings;
    private final BlobStoreManager blobStoreManager;
    private final BlobStoreDirectories blobStoreDirectories;
    private final BlobStoreJpaRepository blobStoreJpaRepository;
    private final RepositoryJpaRepository repositoryJpaRepository;
    private final GroupMemberJpaRepository groupMemberJpaRepository;
    private final TransactionOperations transaction;
    private final JdbcTemplate jdbc;
    private final ServletWebServerApplicationContext webServerContext;
    private final Environment environment;

    public FirstRunSetup(
            BlobStoreSettings blobStoreSettings,
            BlobStoreManager blobStoreManager,
            BlobStoreDirectories blobStoreDirectories,
            BlobStoreJpaRepository blobStoreJpaRepository,
            RepositoryJpaRepository repositoryJpaRepository,
            GroupMemberJpaRepository groupMemberJpaRepository,
            TransactionOperations transaction,
            JdbcTemplate jdbc,
            ServletWebServerApplicationContext webServerContext,
            Environment environment) {
        this.blobStoreSettings = blobStoreSettings;
        this.blobStoreManager = blobStoreManager;
        this.blobStoreDirectories = blobStoreDirectories;
        this.blobStoreJpaRepository = blobStoreJpaRepository;
        this.repositoryJpaRepository = repositoryJpaRepository;
        this.groupMemberJpaRepository = groupMemberJpaRepository;
        this.transaction = transaction;
        this.jdbc = jdbc;
        this.webServerContext = webServerContext;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        initializeBlobStores();
        warnAboutRemovedSetting();
        // Together or not at all: what is there is never completed later. And by one instance only.
        transaction.executeWithoutResult(status -> initializeDefaultRepositories());
        reportUnwritableDirectories();

        int port = webServerContext.getWebServer().getPort();
        log.info("MegaRepo started on port {}", port);
    }

    private void initializeBlobStores() {
        log.info("Initializing the blob stores from the database, data directory {}", blobStoreDirectories.dataDirectory());
        createDataDirectory();
        List<String> elsewhere = blobStoreSettings.loadAll();
        if (!elsewhere.isEmpty()) {
            log.warn("""
                    {} blob store(s) are not in the data directory {}, but in the working directory, where \
                    versions before 0.11.0 put them. They are used where they are, nothing is lost. Include \
                    them in your backup. To move them, stop MegaRepo and move the directories:{}""",
                    elsewhere.size(), blobStoreDirectories.dataDirectory(), String.join("", elsewhere));
        }
    }

    /** Downloads work, so without this the first failed upload would be the first to say so. */
    private void reportUnwritableDirectories() {
        List<String> unwritable = blobStoreManager.list().stream()
                .flatMap(blobStore -> blobStoreManager.directory(blobStore.getName()).stream())
                .filter(directory -> !Files.isWritable(directory))
                .map(directory -> "%n  %s belongs to user %s".formatted(directory, ownerOf(directory)))
                .toList();
        if (!unwritable.isEmpty()) {
            log.error("""
                    Nothing can be uploaded: MegaRepo runs as user {} and must not write to {} director(ies). In \
                    Docker this happens after an upgrade from 0.10.0 or older, see "Files Belong to Another \
                    User" in docs/upgrade-guide.md.{}""",
                    ownerOf(Path.of("/proc/self")), unwritable.size(), String.join("", unwritable));
        }
    }

    /** By its number, because the name means somebody else in another container. */
    private static String ownerOf(Path path) {
        try {
            return String.valueOf(Files.getAttribute(path, "unix:uid"));
        } catch (IOException | RuntimeException e) {
            return "?";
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

    private void initializeDefaultRepositories() {
        if (repositoryJpaRepository.count() > 0) {
            return;
        }
        jdbc.query("SELECT pg_advisory_xact_lock(?)", row -> {}, FIRST_RUN_LOCK);
        if (repositoryJpaRepository.count() > 0) {
            return; // Another instance has been faster.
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
