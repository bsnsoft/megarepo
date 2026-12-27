package de.bsnsoft.megarepo.format.npm.registry;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.entity.NpmDistTagEntity;
import de.bsnsoft.megarepo.database.repository.NpmDistTagJpaRepository;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NpmDistTagsTest {

    private static final UUID REPO = UUID.randomUUID();
    private static final String PACKAGE = "pkg";

    private final Map<String, UUID> stored = new TreeMap<>();
    private final List<Version> versions = new ArrayList<>();
    private NpmDistTags tags;

    @BeforeEach
    void setUp() {
        NpmDistTagJpaRepository repository = mock(NpmDistTagJpaRepository.class);
        when(repository.findByRepositoryIdAndPackageNameOrderByTag(REPO, PACKAGE)).thenAnswer(call -> stored
                .entrySet().stream()
                .map(tag -> new NpmDistTagEntity(REPO, PACKAGE, tag.getKey(), tag.getValue()))
                .toList());
        doAnswer(call -> stored.put(call.getArgument(2), call.getArgument(3)))
                .when(repository).point(eq(REPO), eq(PACKAGE), any(), any());
        tags = new NpmDistTags(repository);
    }

    @Test
    void publishMovesLatestUnlessAnotherTagIsRequested() {
        publish("1.0.0", Map.of("latest", "1.0.0"));
        publish("2.0.0", Map.of("latest", "2.0.0"));
        publish("3.0.0-beta.1", Map.of("beta", "3.0.0-beta.1"));
        publish("1.2.4", Map.of("legacy", "1.2.4"));

        assertThat(current()).isEqualTo(Map.of(
                "latest", "2.0.0", "beta", "3.0.0-beta.1", "legacy", "1.2.4"));
    }

    @Test
    void anExplicitLatestWinsOverTheHigherVersion() {
        publish("2.0.0", Map.of("latest", "2.0.0"));
        publish("1.2.4", Map.of("latest", "1.2.4"));

        assertThat(current()).isEqualTo(Map.of("latest", "1.2.4"));
    }

    @Test
    void theFirstVersionIsLatestWhateverItsTag() {
        publish("1.0.0-beta.1", Map.of("beta", "1.0.0-beta.1"));
        publish("1.0.0-beta.2", Map.of("beta", "1.0.0-beta.2"));

        assertThat(current()).isEqualTo(Map.of("latest", "1.0.0-beta.1", "beta", "1.0.0-beta.2"));
    }

    @Test
    void packagesWithoutStoredTagsHaveTheHighestReleaseAsLatest() {
        existing("2.0.0");
        existing("2.1.0-rc.1");
        existing("1.10.0");
        assertThat(current()).isEqualTo(Map.of("latest", "2.0.0"));

        publish("3.0.0-beta.1", Map.of("beta", "3.0.0-beta.1"));
        assertThat(current()).isEqualTo(Map.of("latest", "2.0.0", "beta", "3.0.0-beta.1"));
    }

    @Test
    void onlyPrereleasesHaveTheHighestAsLatest() {
        existing("1.0.0-beta.11");
        existing("1.0.0-beta.2");

        assertThat(current()).isEqualTo(Map.of("latest", "1.0.0-beta.11"));
    }

    @Test
    void uploadedTarballsMayArriveInAnyOrder() {
        for (String version : List.of("1.2.0", "2.0.0", "1.1.0", "2.1.0-rc.1")) {
            publish(version, null);
        }
        assertThat(current()).isEqualTo(Map.of("latest", "2.0.0"));
    }

    @Test
    void anUploadedTarballMovesAStoredLatestOnlyForward() {
        publish("1.0.0", Map.of("latest", "1.0.0"));
        publish("0.9.0", null);
        assertThat(current()).containsEntry("latest", "1.0.0");
        publish("2.0.0-rc.1", null);
        assertThat(current()).containsEntry("latest", "1.0.0");
        publish("1.1.0", null);
        assertThat(current()).containsEntry("latest", "1.1.0");
    }

    @Test
    void aTagOfADeletedVersionIsGone() {
        publish("1.0.0", Map.of("latest", "1.0.0"));
        publish("2.0.0", Map.of("latest", "2.0.0", "next", "2.0.0"));
        versions.removeLast();

        assertThat(current()).isEqualTo(Map.of("latest", "1.0.0"));
    }

    @Test
    void tagNamesMustNotReadAsAVersion() {
        assertThat(List.of("latest", "beta", "next-7", "release-1.x"))
                .allMatch(NpmDistTags::isValidName);
        assertThat(List.of("", " ", "1", "1.0.0", "v2", "1.x", "1.0.0-beta", "a/b", "a\u0000", "x".repeat(201)))
                .noneMatch(NpmDistTags::isValidName);
    }

    private Map<String, String> current() {
        return tags.of(REPO, PACKAGE, versions);
    }

    private void publish(String number, Map<String, String> requested) {
        List<Version> before = List.copyOf(versions);
        Version version = existing(number);
        tags.afterPublish(REPO, PACKAGE, before, Map.of(number, version.component().getId()), requested);
    }

    private Version existing(String number) {
        ComponentEntity component = new ComponentEntity();
        component.setId(UUID.randomUUID());
        component.setVersion(number);
        Version version = new Version(component, new AssetEntity());
        versions.add(version);
        return version;
    }
}
