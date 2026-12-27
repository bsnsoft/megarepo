package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the npm client relies on in a hosted repository, request by request: the package
 * document after {@code npm publish}, {@code npm dist-tag}, {@code npm deprecate} and
 * {@code npm unpublish}, and packages that were published before MegaRepo stored manifests.
 */
class NpmHostedEndToEndTest extends HostedRepositoryTestBase {

    private static final String REPO = "/repository/npm-hosted/";
    private static final String INSTALL =
            "application/vnd.npm.install-v1+json; q=1.0, application/json; q=0.8, */*";

    @Autowired private ComponentJpaRepository components;
    @Autowired private AssetJpaRepository assets;
    @Autowired private RepositoryJpaRepository repositories;
    @Autowired private ApplicationContext context;

    @Test
    @DisplayName("the published manifest is served, directly and through a group")
    void publishedManifestIsServed() {
        publish("@e2e/lib", "1.0.0", "latest", Map.of(
                "dependencies", Map.of("e2e-dep", "^1.0.0"),
                "optionalDependencies", Map.of("e2e-opt", "*"),
                "peerDependencies", Map.of("e2e-peer", "*"),
                "peerDependenciesMeta", Map.of("e2e-peer", Map.of("optional", true)),
                "bin", Map.of("lib", "cli.js"),
                "engines", Map.of("node", ">=18"),
                "os", List.of("linux"),
                "cpu", List.of("x64"),
                "scripts", Map.of("postinstall", "node x.js")));
        createRepository("npm-e2e-group", "npm", "GROUP", Map.of("group", Map.of("memberNames", List.of("npm-hosted"))));

        for (String base : List.of(REPO, "/repository/npm-e2e-group/")) {
            JsonNode full = get(base + "@e2e%2flib").json().at("/versions/1.0.0");
            assertThat(full.at("/dependencies/e2e-dep").asText()).isEqualTo("^1.0.0");
            assertThat(full.at("/scripts/postinstall").asText()).isEqualTo("node x.js");

            Response response = get(base + "@e2e%2flib", "Accept", INSTALL);
            assertThat(response.contentType()).startsWith("application/vnd.npm.install-v1+json");
            JsonNode version = response.json().at("/versions/1.0.0");
            assertThat(version.properties().stream().map(Map.Entry::getKey)).containsExactlyInAnyOrder(
                    "name", "version", "dependencies", "optionalDependencies", "peerDependencies",
                    "peerDependenciesMeta", "bin", "engines", "os", "cpu", "hasInstallScript", "dist");

            String tarball = version.at("/dist/tarball").asText();
            assertThat(get(tarball.substring(tarball.indexOf("/repository/"))).status()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("tags: --tag, dist-tag add, ls and rm")
    void distTags() {
        publish("e2e-tags", "1.0.0", "latest", Map.of());
        publish("e2e-tags", "2.0.0-beta.1", "beta", Map.of());
        assertThat(tags("e2e-tags")).isEqualTo(Map.of("latest", "1.0.0", "beta", "2.0.0-beta.1"));

        String path = REPO + "-/package/e2e-tags/dist-tags";
        assertThat(put(path + "/stable", "\"1.0.0\"").status()).isEqualTo(201);
        assertThat(put(path + "/beta", "\"1.0.0\"").status()).isEqualTo(201);
        assertThat(get(path).json()).isEqualTo(JSON.valueToTree(
                Map.of("latest", "1.0.0", "beta", "1.0.0", "stable", "1.0.0")));
        assertThat(delete(path + "/beta").status()).isEqualTo(200);
        assertThat(tags("e2e-tags")).isEqualTo(Map.of("latest", "1.0.0", "stable", "1.0.0"));

        assertThat(put(path + "/stable", "\"9.9.9\"")).satisfies(refused(404, "Version not found"));
        assertThat(put(path + "/1.x", "\"1.0.0\"")).satisfies(refused(400, "Invalid dist-tag"));
        assertThat(delete(path + "/beta")).satisfies(refused(404, "not a dist-tag"));
        assertThat(delete(path + "/latest")).satisfies(refused(400, "latest cannot be removed"));
        assertThat(get(REPO + "-/package/e2e-unknown/dist-tags").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("npm deprecate sends the document back with a message, or an empty one to undo it")
    void deprecate() {
        publish("e2e-old", "1.0.0", "latest", Map.of());
        publish("e2e-old", "2.0.0", "latest", Map.of());

        var document = (ObjectNode) get(REPO + "e2e-old").json();
        var version = (ObjectNode) document.at("/versions/1.0.0");
        version.put("deprecated", "use 2.x");
        assertThat(putJson(REPO + "e2e-old", document).status()).isEqualTo(201);

        JsonNode after = get(REPO + "e2e-old", "Accept", INSTALL).json();
        assertThat(after.at("/versions/1.0.0/deprecated").asText()).isEqualTo("use 2.x");
        assertThat(after.at("/versions/2.0.0").has("deprecated")).isFalse();

        assertThat(putJson(REPO + "e2e-old", document))
                .as("the document is based on the state before the deprecation")
                .satisfies(refused(409, "changed in the meantime"));

        document = (ObjectNode) get(REPO + "e2e-old").json();
        ((ObjectNode) document.at("/versions/1.0.0")).put("deprecated", "");
        assertThat(putJson(REPO + "e2e-old", document).status()).isEqualTo(201);
        assertThat(get(REPO + "e2e-old").json().at("/versions/1.0.0").has("deprecated")).isFalse();
    }

    @Test
    @DisplayName("a document that names an unpublished version needs its tarball")
    void aVersionNeedsItsTarball() {
        publish("e2e-incomplete", "1.0.0", "latest", Map.of());

        assertThat(putJson(REPO + "e2e-incomplete", Map.of("versions", Map.of("1.1.0", Map.of()))))
                .satisfies(refused(400, "_attachments"));
        assertThat(putJson(REPO + "e2e-incomplete", Map.of("versions", Map.of())).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("npm unpublish removes a version, its tags and its tarball, or the whole package")
    void unpublish() {
        publish("e2e-gone", "1.0.0", "latest", Map.of());
        publish("e2e-gone", "2.0.0", "latest", Map.of());
        publish("e2e-gone", "3.0.0-rc.1", "next", Map.of());

        // npm unpublish e2e-gone@2.0.0
        var document = (ObjectNode) get(REPO + "e2e-gone").json();
        ((ObjectNode) document.get("versions")).remove("2.0.0");
        assertThat(putJson(REPO + "e2e-gone/-rev/" + document.get("_rev").asText(), document).status()).isEqualTo(200);
        assertThat(delete(REPO + "-/e2e-gone-2.0.0.tgz/-rev/" + revision("e2e-gone")).status()).isEqualTo(200);

        assertThat(tags("e2e-gone")).isEqualTo(Map.of("latest", "1.0.0", "next", "3.0.0-rc.1"));
        assertThat(get(REPO + "-/e2e-gone-2.0.0.tgz").status()).isEqualTo(404);
        assertThat(components.findByRepositoryIdAndNamespaceAndName(npmHosted(), null, "e2e-gone"))
                .extracting(ComponentEntity::getVersion).containsExactlyInAnyOrder("1.0.0", "3.0.0-rc.1");

        // npm unpublish e2e-gone --force
        assertThat(delete(REPO + "e2e-gone").status()).as("without a revision nothing happens").isEqualTo(404);
        assertThat(delete(REPO + "e2e-gone/-rev/" + document.get("_rev").asText()))
                .satisfies(refused(409, "changed in the meantime"));
        assertThat(delete(REPO + "e2e-gone/-rev/" + revision("e2e-gone")).status()).isEqualTo(200);
        assertThat(get(REPO + "e2e-gone").status()).isEqualTo(404);
        assertThat(assets.findByRepositoryIdAndPath(npmHosted(), "-/e2e-gone-1.0.0.tgz")).isEmpty();
    }

    @Test
    @DisplayName("packages from before this release get their manifest from the tarball")
    void backfillsManifestsFromTarballs() {
        // As an earlier release left them behind: no manifest, no tags.
        Map<String, Object> manifest = Map.of("dependencies", Map.of("e2e-dep", "^2.0.0"));
        publish("e2e-before", "1.0.0", "latest", manifest);
        publish("e2e-before", "1.1.0", "latest", manifest);
        publish("e2e-before", "2.0.0-rc.1", "next", manifest);
        publishTarball("e2e-broken", "1.0.0", "latest", Map.of("name", "e2e-broken"), "no tarball".getBytes());
        forgetManifests("e2e-before");
        forgetManifests("e2e-broken");

        // Asked for before the background pass got there.
        assertThat(get(REPO + "e2e-before", "Accept", INSTALL).json()
                .at("/versions/1.0.0/dependencies/e2e-dep").asText()).isEqualTo("^2.0.0");
        assertThat(attributes("e2e-before")).allSatisfy(attributes -> assertThat(attributes).containsKey("manifest"));

        // The background pass itself.
        forgetManifests("e2e-before");
        // The format modules are not on the compile classpath of the application.
        ReflectionTestUtils.invokeMethod(context.getBean("npmManifestBackfill"), "readAll");
        assertThat(attributes("e2e-before")).allSatisfy(attributes -> assertThat(attributes).containsKey("manifest"));

        assertThat(attributes("e2e-broken").getFirst()).containsKey("manifestError");
        JsonNode broken = get(REPO + "e2e-broken").json();
        assertThat(broken.at("/versions/1.0.0/dist/integrity").asText()).startsWith("sha512-");
        assertThat(broken.at("/dist-tags/latest").asText()).isEqualTo("1.0.0");
    }

    @Test
    @DisplayName("a tarball uploaded through the REST API is served with its dependencies")
    void uploadedTarball() {
        byte[] tarball = tarball(Map.of(
                "name", "e2e-upload", "version", "1.0.0", "dependencies", Map.of("e2e-dep", "^1.0.0")));

        Response response = postForm("/api/v1/components/upload?repository=npm-hosted", "p.tgz", Map.of("file", tarball));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        assertThat(get(REPO + "e2e-upload").json().at("/versions/1.0.0/dependencies/e2e-dep").asText())
                .isEqualTo("^1.0.0");
    }

    // ------------------------------------------------------------------ helpers

    private void publish(String name, String version, String tag, Map<String, Object> manifest) {
        Map<String, Object> packageJson = new HashMap<>(manifest);
        packageJson.put("name", name);
        packageJson.put("version", version);
        publishTarball(name, version, tag, packageJson, tarball(packageJson));
    }

    /** The request {@code npm publish} sends. */
    private void publishTarball(String name, String version, String tag, Map<String, Object> manifest, byte[] tarball) {
        Response response = putJson(REPO + name.replace("/", "%2f"), Map.of(
                "_id", name,
                "name", name,
                "dist-tags", Map.of(tag, version),
                "versions", Map.of(version, manifest),
                "_attachments", Map.of(name + "-" + version + ".tgz",
                        Map.of("data", Base64.getEncoder().encodeToString(tarball), "length", tarball.length))));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
    }

    private static byte[] tarball(Map<String, Object> packageJson) {
        try {
            byte[] content = JSON.writeValueAsBytes(packageJson);
            byte[] header = new byte[512];
            byte[] name = "package/package.json".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(name, 0, header, 0, name.length);
            byte[] size = "%011o".formatted(content.length).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(size, 0, header, 124, size.length);
            header[156] = '0';
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
                gzip.write(header);
                gzip.write(content);
                gzip.write(new byte[512 - content.length % 512 + 1024]);
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Map<?, ?> tags(String name) {
        return JSON.convertValue(get(REPO + name).json().get("dist-tags"), Map.class);
    }

    private String revision(String name) {
        return get(REPO + name + "?write=true").json().get("_rev").asText();
    }

    private static Consumer<Response> refused(int status, String message) {
        return response -> {
            assertThat(response.status()).as(response.body()).isEqualTo(status);
            assertThat(response.json().path("error").asText()).as("npm prints this field").contains(message);
        };
    }

    private UUID npmHosted() {
        return repositories.findByName("npm-hosted").orElseThrow().getId();
    }

    private List<Map<String, Object>> attributes(String name) {
        return components.findByRepositoryIdAndNamespaceAndName(npmHosted(), null, name).stream()
                .map(ComponentEntity::getAttributes).toList();
    }

    private void forgetManifests(String name) {
        var versions = new ArrayList<>(components.findByRepositoryIdAndNamespaceAndName(npmHosted(), null, name));
        versions.forEach(version -> version.getAttributes().keySet().removeAll(List.of("manifest", "manifestError")));
        components.saveAll(versions);
    }
}
