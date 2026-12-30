package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Files whose name has to be written differently in an address. Which spelling a client uses is up
 * to it: Maven writes {@code 1.0+b} and Gradle {@code 1.0%2Bb}.
 */
class FileNamesEndToEndTest extends HostedRepositoryTestBase {

    private static final Map<String, Object> ALLOW_ONCE = Map.of("storage", Map.of("writePolicy", "ALLOW_ONCE"));

    @Autowired
    private AssetJpaRepository assets;

    @Autowired
    private RepositoryJpaRepository repositories;

    @Test
    @DisplayName("a file uploaded in the web UI can be downloaded, whatever its name is")
    void uploadedInTheUi() {
        createHosted("names-ui", "raw", Map.of());
        assertThat(postForm("/api/v1/components/upload?repository=names-ui", "Übersicht 1+2 #3.txt",
                        Map.of("directory", "my docs", "file", "content".getBytes())).status())
                .isEqualTo(201);

        JsonNode asset = get("/api/v1/components?repository=names-ui").json().at("/items/0/assets/0");

        assertThat(asset.path("path").asText()).isEqualTo("my docs/Übersicht 1+2 #3.txt");
        assertThat(asset.path("downloadUrl").asText())
                .isEqualTo("/repository/names-ui/my%20docs/%C3%9Cbersicht%201+2%20%233.txt");
        assertThat(get(asset.path("downloadUrl").asText()).body()).isEqualTo("content");
    }

    @Test
    @DisplayName("both spellings lead to the same file: downloads, uploads, groups and deleting")
    void spellings() {
        createHosted("names-m2", "maven2", ALLOW_ONCE);
        createRepository("names-m2-all", "maven2", "GROUP", Map.of("group", Map.of("memberNames", List.of("names-m2"))));
        String plain = "/org/acme/lib/1.0+b/lib-1.0+b.jar";
        String encoded = plain.replace("+", "%2B");

        assertThat(put("/repository/names-m2" + encoded, "from Gradle").status()).isEqualTo(201);

        for (String repository : List.of("names-m2", "names-m2-all")) {
            assertThat(get("/repository/" + repository + plain).body()).isEqualTo("from Gradle");
            assertThat(get("/repository/" + repository + encoded).body()).isEqualTo("from Gradle");
        }
        assertThat(put("/repository/names-m2" + plain, "again").status()).as("it exists").isEqualTo(400);
        JsonNode component = get("/api/v1/components?repository=names-m2").json().at("/items/0");
        assertThat(component.path("version").asText()).isEqualTo("1.0+b");
        assertThat(delete("/repository/names-m2" + encoded).status()).isEqualTo(200);
        assertThat(get("/repository/names-m2" + plain).status()).isEqualTo(404);
    }

    /** Up to 0.12.0 a file was stored under the spelling of the client. */
    @Test
    @DisplayName("a file from before keeps its address, and is not published a second time under another one")
    void storedByAnEarlierVersion() {
        createHosted("names-old", "raw", ALLOW_ONCE);
        put("/repository/names-old/a+b.txt", "old");
        AssetEntity asset = assets.findByRepositoryIdAndPath(repositoryId("names-old"), "a+b.txt").orElseThrow();
        asset.setPath("a%2Bb.txt");
        assets.save(asset);

        assertThat(get("/repository/names-old/a%2Bb.txt").body()).isEqualTo("old");
        assertThat(put("/repository/names-old/a%2Bb.txt", "new").status()).isEqualTo(400);
        String listed = get("/api/v1/components?repository=names-old").json().at("/items/0/assets/0/downloadUrl").asText();
        assertThat(get(listed).body()).isEqualTo("old");
        assertThat(delete("/repository/names-old/a%2Bb.txt").status()).isEqualTo(200);
        assertThat(get("/repository/names-old/a%2Bb.txt").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("an encoded path cannot leave the repository")
    void traversal() {
        createHosted("names-dots", "raw", Map.of());
        for (String path : List.of("a/%2E%2E/%2E%2E/b", "a%00b", "a/%252E%252E/b%00")) {
            assertThat(put("/repository/names-dots/" + path, "x").status()).as(path).isEqualTo(400);
        }
    }

    private UUID repositoryId(String name) {
        return repositories.findByName(name).orElseThrow().getId();
    }
}
