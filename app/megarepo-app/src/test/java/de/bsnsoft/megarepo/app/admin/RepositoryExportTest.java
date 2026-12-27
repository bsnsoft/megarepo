package de.bsnsoft.megarepo.app.admin;

import de.bsnsoft.megarepo.app.setup.RepositoryPresetLoader;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.BlobStoreJpaRepository;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The export is a file that gets passed around: no credentials in it, and it still imports. */
class RepositoryExportTest {

    @Test
    void exportContainsNoCredentialsAndCanBeImported() {
        RepositoryJpaRepository source = mock(RepositoryJpaRepository.class);
        when(source.findAll()).thenReturn(List.of(
                proxy("maven-central", Map.of("remoteUrl", "https://repo1.maven.org/maven2/")),
                proxy("private-npm", Map.of(
                        "remoteUrl", "https://bob:url-s3cret@npm.example.com/",
                        "username", "bob",
                        "password", "s3cret"))));

        String yaml = new AdminController(null, source, mock(GroupMemberJpaRepository.class)).exportRepos().getBody();

        assertThat(yaml).doesNotContain("s3cret").contains("enter them again for: private-npm\n");

        Map<String, RepositoryEntity> imported = new HashMap<>();
        RepositoryJpaRepository target = mock(RepositoryJpaRepository.class);
        when(target.findByName(anyString())).thenReturn(Optional.empty());
        when(target.save(any())).thenAnswer(call -> {
            RepositoryEntity entity = call.getArgument(0);
            imported.put(entity.getName(), entity);
            return entity;
        });
        var loader = new RepositoryPresetLoader(
                target, mock(GroupMemberJpaRepository.class), mock(BlobStoreJpaRepository.class),
                mock(BlobStoreManager.class));

        assertThat(loader.loadFromYamlString(yaml).created()).containsExactly("maven-central", "private-npm");
        assertThat(imported.get("private-npm").getAttributes())
                .isEqualTo(Map.of("proxy", Map.of("remoteUrl", "https://npm.example.com/")));
    }

    private static RepositoryEntity proxy(String name, Map<String, Object> proxy) {
        var entity = new RepositoryEntity();
        entity.setName(name);
        entity.setFormat("npm");
        entity.setType("PROXY");
        entity.setAttributes(Map.of("proxy", proxy));
        return entity;
    }
}
