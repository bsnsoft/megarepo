package de.bsnsoft.megarepo.format.maven.metadata;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.maven.MavenCleanupGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HostedMetadataTest {

    private static final UUID REPOSITORY = UUID.randomUUID();
    private static final String PATH = "com/acme/lib/maven-metadata.xml";
    private static final String STORED = """
            <?xml version="1.0" encoding="UTF-8"?>
            <metadata modelVersion="1.1.0">
              <groupId>com.acme</groupId>
              <artifactId>lib</artifactId>
              <versioning>
                <latest>2.0.0</latest>
                <release>2.0.0</release>
                <versions>
                  <version>1.9.0</version>
                  <version>1.10.0-rc1</version>
                  <version>1.10.0</version>
                  <version>2.0.0</version>
                </versions>
                <lastUpdated>20261230120000</lastUpdated>
              </versioning>
              <somethingNew kept="yes"/>
            </metadata>
            """;

    private final ComponentJpaRepository components = mock(ComponentJpaRepository.class);
    private final HostedMetadata metadata = new HostedMetadata(components);

    @Test
    @DisplayName("as long as all versions are there, the file is what the client has uploaded")
    void unchanged() {
        there("1.9.0", "1.10.0-rc1", "1.10.0", "2.0.0", "3.0.0");

        var answer = (ContentResponse) metadata.current(REPOSITORY, PATH, stored(STORED));

        assertThat(text(answer)).isEqualTo(STORED);
        assertThat(answer.checksums()).containsEntry("sha1", "as-stored");
    }

    @Test
    @DisplayName("a deleted version is not listed, and latest and release name the newest that is left")
    void deletedVersion() {
        there("1.9.0", "1.10.0-rc1", "1.10.0");

        var answer = (ContentResponse) metadata.current(REPOSITORY, PATH, stored(STORED));

        String expected = STORED
                .replace("      <version>2.0.0</version>\n", "")
                .replace("<latest>2.0.0<", "<latest>1.10.0<")
                .replace("<release>2.0.0<", "<release>1.10.0<");
        assertThat(text(answer)).isEqualTo(expected);
        assertThat(answer.contentLength()).isEqualTo(expected.getBytes(StandardCharsets.UTF_8).length);
        assertThat(answer.checksums())
                .isEqualTo(HostedMetadata.checksums(expected.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("without a release there is no element for it")
    void onlySnapshotsLeft() {
        String xml = STORED.replace("1.9.0", "1.9.0-SNAPSHOT");
        there("1.9.0-SNAPSHOT");

        String answer = text(metadata.current(REPOSITORY, PATH, stored(xml)));

        assertThat(answer).contains("<latest>1.9.0-SNAPSHOT</latest>").doesNotContain("<release>");
    }

    @Test
    @DisplayName("if nothing is left, there is no file")
    void allDeleted() {
        there();
        assertThat(metadata.current(REPOSITORY, PATH, stored(STORED)).isNotFound()).isTrue();
    }

    @Test
    @DisplayName("the file of a snapshot version goes with the version")
    void snapshot() {
        String path = "com/acme/lib/1.0-SNAPSHOT/maven-metadata.xml";
        String xml = "<metadata><version>1.0-SNAPSHOT</version></metadata>";
        assertThat(metadata.current(REPOSITORY, path, stored(xml)).isNotFound()).isTrue();

        when(components.existsByRepositoryIdAndNamespaceAndNameAndVersion(REPOSITORY, "com.acme", "lib", "1.0-SNAPSHOT"))
                .thenReturn(true);
        assertThat(text(metadata.current(REPOSITORY, path, stored(xml)))).isEqualTo(xml);
    }

    @Test
    @DisplayName("the list of the plugins of a group has no versions, and stays as it is")
    void pluginPrefixes() {
        String xml = "<metadata><plugins><plugin><prefix>acme</prefix></plugin></plugins></metadata>";

        assertThat(text(metadata.current(REPOSITORY, "com/acme/maven-metadata.xml", stored(xml)))).isEqualTo(xml);
        assertThat(text(metadata.current(REPOSITORY, "acme/maven-metadata.xml", stored(xml)))).isEqualTo(xml);
        assertThat(text(metadata.current(REPOSITORY, "maven-metadata.xml", stored(xml)))).isEqualTo(xml);
    }

    @Test
    @DisplayName("a cleanup policy leaves the file alone while there is a version")
    void cleanup() {
        when(components.existsByRepositoryIdAndNamespaceAndName(REPOSITORY, "com.acme", "lib")).thenReturn(true);
        when(components.existsByRepositoryIdAndNamespace(REPOSITORY, "com.acme")).thenReturn(true);
        when(components.existsByRepositoryIdAndNamespaceAndNameAndVersion(REPOSITORY, "com.acme", "lib", "1.0-SNAPSHOT"))
                .thenReturn(true);
        var jar = asset("com/acme/lib/1.0/lib-1.0.jar");
        var abandoned = asset("com/acme/gone/maven-metadata.xml");
        var abandonedSnapshot = asset("com/acme/lib/2.0-SNAPSHOT/maven-metadata.xml");

        assertThat(new MavenCleanupGuard(metadata).deletable(List.of(
                        asset(PATH), jar, abandoned, abandonedSnapshot,
                        asset("com/acme/maven-metadata.xml"), asset("com/acme/lib/1.0-SNAPSHOT/maven-metadata.xml"))))
                .containsExactly(jar, abandoned, abandonedSnapshot);
    }

    private void there(String... versions) {
        when(components.findVersions(REPOSITORY, "com.acme", "lib")).thenReturn(Set.of(versions));
    }

    private static AssetEntity asset(String path) {
        var asset = new AssetEntity();
        asset.setRepositoryId(REPOSITORY);
        asset.setPath(path);
        return asset;
    }

    private static ContentResponse stored(String xml) {
        byte[] content = xml.getBytes(StandardCharsets.UTF_8);
        return new ContentResponse(new ByteArrayInputStream(content), "application/xml", content.length, Map.of(),
                Map.of("sha1", "as-stored"));
    }

    private static String text(FormatResponse response) {
        try {
            return new String(((ContentResponse) response).content().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
