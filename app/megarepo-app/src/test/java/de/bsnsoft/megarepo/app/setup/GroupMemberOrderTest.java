package de.bsnsoft.megarepo.app.setup;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionOperations;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Hosted repositories come first in the groups MegaRepo creates. Groups that already
 * exist are only reported.
 */
class GroupMemberOrderTest {

    private final RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);
    private final GroupMemberJpaRepository groupMembers = mock(GroupMemberJpaRepository.class);
    private final BlobStoreManager blobStores = mock(BlobStoreManager.class);
    private final Map<String, RepositoryEntity> created = new HashMap<>();
    private final List<GroupMemberEntity> members = new ArrayList<>();

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(GroupMemberOrderCheck.class);

    @BeforeEach
    void setUp() {
        when(blobStores.directory(any())).thenReturn(Optional.of(Path.of("data")));
        when(repositories.save(any())).thenAnswer(call -> {
            RepositoryEntity entity = call.getArgument(0);
            entity.setId(UUID.randomUUID());
            created.put(entity.getName(), entity);
            return entity;
        });
        when(repositories.findByName(any())).thenAnswer(call -> Optional.ofNullable(created.get(call.<String>getArgument(0))));
        when(groupMembers.save(any())).thenAnswer(call -> {
            members.add(call.getArgument(0));
            return call.getArgument(0);
        });
        log.start();
        logger.addAppender(log);
    }

    @AfterEach
    void detachLog() {
        logger.detachAppender(log);
    }

    @Test
    @DisplayName("a new installation asks the hosted repositories first, in every group")
    void firstRunSetup() {
        firstRun().run(null);

        assertHostedRepositoriesComeFirst("maven-public", "npm-public", "pypi-public", "nuget-public", "docker-public");
    }

    @Test
    @DisplayName("the default preset does the same")
    void defaultPreset() {
        new RepositoryPresetLoader(repositories, groupMembers, mock(BlobStoreJpaRepository.class), blobStores)
                .loadPreset("default");

        assertHostedRepositoriesComeFirst("maven-public", "npm-public", "pypi-public", "nuget-public", "docker-public");
    }

    @Test
    @DisplayName("an existing installation keeps its groups as they are")
    void existingInstallationIsNotChanged() {
        when(repositories.count()).thenReturn(1L);

        firstRun().run(null);

        verify(repositories, never()).save(any());
        verify(groupMembers, never()).save(any());
    }

    @Test
    @DisplayName("the start names every group with a proxy before a hosted repository, once")
    void startWarnsAboutExistingGroups() {
        RepositoryConfig central = repository("maven-central", RepositoryType.PROXY);
        RepositoryConfig releases = repository("maven-releases", RepositoryType.HOSTED);
        RepositoryConfig snapshots = repository("maven-snapshots", RepositoryType.HOSTED);
        RepositoryConfig old = repository("maven-public", RepositoryType.GROUP);
        RepositoryConfig mixed = repository("mixed", RepositoryType.GROUP);
        RepositoryConfig right = repository("right", RepositoryType.GROUP);
        RepositoryConfig proxiesOnly = repository("proxies-only", RepositoryType.GROUP);
        RepositoryConfig nested = repository("nested", RepositoryType.GROUP);
        RepositoryConfigService service = mock(RepositoryConfigService.class);
        when(service.getAllRepositories())
                .thenReturn(List.of(central, releases, snapshots, old, mixed, right, proxiesOnly, nested));
        when(service.getGroupMembers(old.id())).thenReturn(List.of(central, releases, snapshots));
        when(service.getGroupMembers(mixed.id())).thenReturn(List.of(releases, central, snapshots));
        when(service.getGroupMembers(right.id())).thenReturn(List.of(releases, snapshots, central));
        when(service.getGroupMembers(proxiesOnly.id())).thenReturn(List.of(central));
        when(service.getGroupMembers(nested.id())).thenReturn(List.of(proxiesOnly, releases));

        new GroupMemberOrderCheck(service, new GroupMemberResolver(service)).run(null);

        assertThat(log.list).extracting(ILoggingEvent::getLevel).containsOnly(Level.WARN);
        assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage)
                .satisfiesExactly(
                        message -> assertThat(message)
                                .startsWith("Group 'maven-public' asks a proxy before the hosted maven-releases, maven-snapshots:"),
                        message -> assertThat(message)
                                .startsWith("Group 'mixed' asks a proxy before the hosted maven-snapshots:"),
                        message -> assertThat(message)
                                .startsWith("Group 'nested' asks a proxy before the hosted maven-releases:"));
    }

    private void assertHostedRepositoriesComeFirst(String... groups) {
        for (String group : groups) {
            List<String> types = members.stream()
                    .filter(member -> member.getGroupRepoId().equals(created.get(group).getId()))
                    .sorted(Comparator.comparing(GroupMemberEntity::getSortOrder))
                    .map(member -> typeOf(member.getMemberRepoId()))
                    .toList();
            assertThat(types).as(group).hasSizeGreaterThan(1).contains("HOSTED", "PROXY")
                    .isSortedAccordingTo(Comparator.comparing(Arrays.asList("HOSTED", "PROXY")::indexOf));
        }
    }

    private String typeOf(UUID id) {
        return created.values().stream().filter(entity -> entity.getId().equals(id)).findFirst().orElseThrow().getType();
    }

    private FirstRunSetup firstRun() {
        var context = mock(ServletWebServerApplicationContext.class);
        when(context.getWebServer()).thenReturn(mock(WebServer.class));
        return new FirstRunSetup(
                mock(BlobStoreSettings.class), blobStores, new BlobStoreDirectories("data"),
                mock(BlobStoreJpaRepository.class), repositories, groupMembers,
                TransactionOperations.withoutTransaction(), mock(JdbcTemplate.class), context, new MockEnvironment());
    }

    private static RepositoryConfig repository(String name, RepositoryType type) {
        return new RepositoryConfig(UUID.randomUUID(), name, "maven2", type, true, "default", Map.of());
    }
}
