package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The write policy of hosted repositories on every way an artifact can take into one: the
 * upload of each format and {@code POST /api/v1/components/upload}.
 */
class WritePolicyEndToEndTest extends HostedRepositoryTestBase {

    private static final Map<String, Object> ALLOW = policy("ALLOW");
    private static final Map<String, Object> ALLOW_ONCE = policy("ALLOW_ONCE");
    private static final Map<String, Object> DENY = policy("DENY");

    // ------------------------------------------------------------------ the setting

    @Test
    @DisplayName("new repositories protect releases; the setting survives an update that omits it")
    void defaultsAndUpdates() {
        assertThat(policyOf(createHosted("wp-maven", "maven2", Map.of()))).isEqualTo("ALLOW_ONCE");
        assertThat(policyOf(createHosted("wp-snapshots", "maven2", Map.of("maven", Map.of("versionPolicy", "SNAPSHOT")))))
                .isEqualTo("ALLOW");
        assertThat(policyOf(createHosted("wp-npm", "npm", Map.of()))).isEqualTo("ALLOW_ONCE");
        assertThat(policyOf(createHosted("wp-raw", "raw", Map.of()))).isEqualTo("ALLOW");
        assertThat(policyOf(createHosted("wp-flat", "raw", Map.of("writePolicy", "allow_once")))).isEqualTo("ALLOW_ONCE");
        assertThat(policyOf(get("/api/v1/repositories/maven-releases").json().path("attributes")))
                .as("created on the first start").isEqualTo("ALLOW_ONCE");
        assertThat(policyOf(get("/api/v1/repositories/maven-snapshots").json().path("attributes"))).isEqualTo("ALLOW");

        assertThat(policyOf(update("wp-flat", Map.of()).json().path("attributes"))).isEqualTo("ALLOW_ONCE");
        assertThat(policyOf(update("wp-flat", DENY).json().path("attributes"))).isEqualTo("DENY");
        assertThat(update("wp-flat", policy("READ_ONLY")).status()).isEqualTo(400);
        assertThat(update("wp-flat", Map.of("writePolicy", "ALLOW", "storage", Map.of("writePolicy", "DENY"))).status())
                .isEqualTo(400);
        assertThat(createRepository("wp-typo", "raw", "HOSTED", policy("ONCE")).status()).isEqualTo(400);
        assertThat(createRepository("wp-group", "raw", "GROUP", Map.of("group", Map.of("memberNames", List.of("wp-raw"))))
                .json().path("attributes").has("storage")).isFalse();
    }

    @Test
    @DisplayName("an exported repository list brings the setting back")
    void exportAndImport() {
        createHosted("wp-export", "npm", ALLOW);
        assertThat(get("/api/v1/admin/export-repos").body())
                .contains("  - name: wp-export\n    format: npm\n    type: hosted\n    writePolicy: ALLOW\n");

        Response imported = post("/api/v1/admin/import-repos", """
                repositories:
                  - {name: wp-import, format: npm, type: hosted, writePolicy: ALLOW}
                  - {name: wp-import-default, format: npm, type: hosted}
                """, "Content-Type", "text/yaml");
        assertThat(imported.status()).as(imported.body()).isEqualTo(200);
        assertThat(policyOf(get("/api/v1/repositories/wp-import").json().path("attributes"))).isEqualTo("ALLOW");
        assertThat(policyOf(get("/api/v1/repositories/wp-import-default").json().path("attributes")))
                .isEqualTo("ALLOW_ONCE");
    }

    @Test
    @DisplayName("of two overlapping uploads of one file, the one that finishes first stays")
    void overlappingUploads() throws Exception {
        createHosted("wp-race-raw", "raw", ALLOW_ONCE);
        createHosted("wp-race-maven", "maven2", ALLOW_ONCE);
        for (String path : List.of(
                "/repository/wp-race-raw/f.txt", "/repository/wp-race-maven/org/acme/a/1.0/a-1.0.jar")) {
            String slow = putInterrupted(path, "slow", () ->
                    assertThat(put(path, "fast").status()).isEqualTo(201));

            assertThat(slow).contains(" 400 ");
            assertThat(get(path).body()).isEqualTo("fast");
        }
    }

    // ------------------------------------------------------------------ Maven

    @Test
    @DisplayName("Maven, ALLOW_ONCE: a release stays, metadata, checksums, signatures and snapshots go through")
    void mavenAllowOnce() {
        createHosted("wp-m2", "maven2", ALLOW_ONCE);
        String release = "/repository/wp-m2/org/acme/lib/1.0/lib-1.0";
        String metadata = "/repository/wp-m2/org/acme/lib/maven-metadata.xml";

        for (String file : List.of(".jar", ".jar.asc", ".pom", "-sources.jar")) {
            assertThat(put(release + file, "first").status()).as(file).isEqualTo(201);
            assertThat(put(release + file + ".sha1", "0").status()).as(file).isEqualTo(201);
        }
        assertThat(put(metadata, "<metadata/>").status()).isEqualTo(201);

        for (String file : List.of(".jar", ".jar.asc", ".pom", "-sources.jar")) {
            assertThat(put(release + file, "second")).as(file).satisfies(refusedReplacement("wp-m2"));
            assertThat(get(release + file).body()).isEqualTo("first");
        }
        assertThat(put(release + ".jar.sha1", "0").status()).isEqualTo(201);
        assertThat(put(metadata, "<metadata><groupId>org.acme</groupId></metadata>").status()).isEqualTo(201);
        assertThat(put(metadata + ".sha1", "0").status()).isEqualTo(201);
        assertThat(put(release + "-javadoc.jar", "a file the version does not have yet").status()).isEqualTo(201);

        String snapshot = "/repository/wp-m2/org/acme/lib/1.1-SNAPSHOT/";
        for (String file : List.of("lib-1.1-SNAPSHOT.jar", "lib-1.1-20261227.120000-1.jar", "maven-metadata.xml")) {
            assertThat(put(snapshot + file, "first").status()).isEqualTo(201);
            assertThat(put(snapshot + file, "second").status()).as(file).isEqualTo(201);
            assertThat(get(snapshot + file).body()).isEqualTo("second");
        }
    }

    @Test
    @DisplayName("a deleted artifact can be uploaded again, which is how an interrupted deployment is repeated")
    void uploadAfterDelete() {
        createHosted("wp-retry", "maven2", ALLOW_ONCE);
        String jar = "/repository/wp-retry/org/acme/lib/1.0/lib-1.0.jar";
        put(jar, "first");
        assertThat(put(jar, "second").status()).isEqualTo(400);

        assertThat(delete(jar).status()).isEqualTo(200);

        assertThat(put(jar, "second").status()).isEqualTo(201);
        assertThat(get(jar).body()).isEqualTo("second");
    }

    @Test
    @DisplayName("Maven through REST: refused as a whole, so no half of an upload is left")
    void mavenRestUpload() {
        createHosted("wp-m2-rest", "maven2", ALLOW_ONCE);
        String target = "/api/v1/components/upload?repository=wp-m2-rest";
        Map<String, Object> pom = Map.of("groupId", "org.acme", "artifactId", "lib", "version", "1.0",
                "file", "<project/>".getBytes());
        assertThat(postForm(target, "lib.pom", pom).status()).isEqualTo(201);
        assertThat(postForm(target, "lib.pom", pom)).satisfies(refusedThroughRest("wp-m2-rest"));

        // The JAR is new, the POM to be generated is not.
        assertThat(postForm(target, "lib.jar", Map.of("groupId", "org.acme", "artifactId", "lib", "version", "1.0",
                "generatePom", "true", "file", "jar".getBytes()))).satisfies(refusedThroughRest("wp-m2-rest"));
        assertThat(get("/repository/wp-m2-rest/org/acme/lib/1.0/lib-1.0.jar").status()).isEqualTo(404);

        Map<String, Object> snapshot = Map.of("groupId", "org.acme", "artifactId", "lib", "version", "2.0-SNAPSHOT",
                "file", "jar".getBytes());
        assertThat(postForm(target, "lib.jar", snapshot).status()).isEqualTo(201);
        assertThat(postForm(target, "lib.jar", snapshot).status()).isEqualTo(201);
    }

    // ------------------------------------------------------------------ npm

    @Test
    @DisplayName("npm, ALLOW_ONCE: a version stays, tags and deprecations can change")
    void npmAllowOnce() {
        createHosted("wp-npm-once", "npm", ALLOW_ONCE);
        assertThat(publish("wp-npm-once", "1.0.0", "first").status()).isEqualTo(201);

        assertThat(publish("wp-npm-once", "1.0.0", "second")).satisfies(refusedReplacement("wp-npm-once"));

        assertThat(npmDescription("wp-npm-once")).as("neither the tarball nor the document changed").isEqualTo("first");
        assertThat(publish("wp-npm-once", "1.0.1", "third").status()).isEqualTo(201);
        assertThat(put("/repository/wp-npm-once/-/package/pkg/dist-tags/lts", "\"1.0.0\"").status()).isEqualTo(201);
        assertThat(putJson("/repository/wp-npm-once/pkg",
                Map.of("versions", Map.of("1.0.0", Map.of("deprecated", "old")))).status()).isEqualTo(201);
        assertThat(get("/repository/wp-npm-once/pkg").json().at("/versions/1.0.0/deprecated").asText()).isEqualTo("old");
    }

    @Test
    @DisplayName("npm, DENY: no versions, no tags, no deprecations")
    void npmDeny() {
        createHosted("wp-npm-deny", "npm", ALLOW);
        publish("wp-npm-deny", "1.0.0", "first");
        update("wp-npm-deny", DENY);

        assertThat(publish("wp-npm-deny", "2.0.0", "x")).satisfies(refusedAsReadOnly("wp-npm-deny"));
        assertThat(put("/repository/wp-npm-deny/-/package/pkg/dist-tags/lts", "\"1.0.0\""))
                .satisfies(refusedAsReadOnly("wp-npm-deny"));
        assertThat(putJson("/repository/wp-npm-deny/pkg",
                Map.of("versions", Map.of("1.0.0", Map.of("deprecated", "old")))))
                .satisfies(refusedAsReadOnly("wp-npm-deny"));
        assertThat(npmDescription("wp-npm-deny")).isEqualTo("first");
    }

    // ------------------------------------------------------------------ PyPI, NuGet, raw, Docker

    @Test
    @DisplayName("PyPI: native and REST upload")
    void pypi() {
        createHosted("wp-pypi", "pypi", ALLOW_ONCE);
        Map<String, Object> form = Map.of(":action", "file_upload", "name", "pkg", "version", "1.0", "content", "x".getBytes());
        assertThat(postForm("/repository/wp-pypi/", "pkg-1.0.tar.gz", form).status()).isEqualTo(201);

        assertThat(postForm("/repository/wp-pypi/", "pkg-1.0.tar.gz", form))
                .satisfies(refusedReplacement("wp-pypi"))
                .satisfies(response -> assertThat(response.body().toLowerCase())
                        .as("what twine upload --skip-existing looks for").contains("updating asset"));
        assertThat(postForm("/api/v1/components/upload?repository=wp-pypi", "pkg-1.0.tar.gz", Map.of("file", "x".getBytes())))
                .satisfies(refusedThroughRest("wp-pypi"));
        assertThat(postForm("/repository/wp-pypi/", "pkg-1.0-py3-none-any.whl", form).status())
                .as("another file of the same version").isEqualTo(201);

        update("wp-pypi", DENY);
        assertThat(postForm("/repository/wp-pypi/", "pkg-2.0.tar.gz", form)).satisfies(refusedAsReadOnly("wp-pypi"));
    }

    @Test
    @DisplayName("NuGet: a version is a conflict under every policy, DENY takes no package")
    void nuget() {
        createHosted("wp-nuget", "nuget", ALLOW);
        String push = "/repository/wp-nuget/api/v2/package";
        assertThat(put(push, nupkg("1.0.0")).status()).isEqualTo(201);
        assertThat(put(push, nupkg("1.0.0")).status()).isEqualTo(409);

        update("wp-nuget", DENY);
        assertThat(put(push, nupkg("2.0.0"))).satisfies(refusedAsReadOnly("wp-nuget"));
        assertThat(postForm("/api/v1/components/upload?repository=wp-nuget", "p.nupkg", Map.of("file", nupkg("2.0.0"))).status())
                .isEqualTo(400);
    }

    @Test
    @DisplayName("raw: ALLOW replaces, ALLOW_ONCE keeps, DENY takes nothing")
    void raw() {
        createHosted("wp-files", "raw", ALLOW);
        String file = "/repository/wp-files/dir/file.txt";
        put(file, "first");
        assertThat(put(file, "second").status()).isEqualTo(201);
        assertThat(get(file).body()).isEqualTo("second");

        update("wp-files", ALLOW_ONCE);
        assertThat(put(file, "third")).satisfies(refusedReplacement("wp-files"));
        assertThat(postForm("/api/v1/components/upload?repository=wp-files", "file.txt",
                Map.of("directory", "dir", "file", "third".getBytes()))).satisfies(refusedThroughRest("wp-files"));
        assertThat(get(file).body()).isEqualTo("second");
        assertThat(put("/repository/wp-files/dir/other.txt", "x").status()).isEqualTo(201);

        update("wp-files", DENY);
        assertThat(put("/repository/wp-files/dir/new.txt", "x")).satisfies(refusedAsReadOnly("wp-files"));
        assertThat(postForm("/api/v1/components/upload?repository=wp-files", "new.txt", Map.of("file", "x".getBytes())).status())
                .isEqualTo(400);
        assertThat(get(file).body()).isEqualTo("second");
    }

    @Test
    @DisplayName("a refused upload reads the body, so the client sees the reason and no broken pipe")
    void largeRefusedUpload() {
        createHosted("wp-large", "raw", DENY);

        assertThat(put("/repository/wp-large/big.bin", new byte[20_000_000])).satisfies(refusedAsReadOnly("wp-large"));
    }

    @Test
    @DisplayName("Docker: a tag stays on its image, pushing the same image again is fine")
    void docker() {
        createHosted("wp-docker", "docker", ALLOW_ONCE);
        String tag = "/repository/wp-docker/v2/app/manifests/1.0";
        assertThat(putManifest(tag, "{\"schemaVersion\":2,\"n\":1}").status()).isEqualTo(201);
        assertThat(putManifest(tag, "{\"schemaVersion\":2,\"n\":1}").status()).isEqualTo(201);

        Response refused = putManifest(tag, "{\"schemaVersion\":2,\"n\":2}");
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.json().at("/errors/0/code").asText()).isEqualTo("DENIED");
        assertThat(refused.json().at("/errors/0/message").asText())
                .startsWith("Repository does not allow updating assets: wp-docker");
        assertThat(putManifest("/repository/wp-docker/v2/app/manifests/1.1", "{\"schemaVersion\":2,\"n\":2}").status())
                .isEqualTo(201);

        update("wp-docker", DENY);
        Response readOnly = putManifest("/repository/wp-docker/v2/app/manifests/1.2", "{\"schemaVersion\":2,\"n\":2}");
        assertThat(readOnly.json().at("/errors/0/message").asText()).isEqualTo("Repository is read only: wp-docker");
        assertThat(postForm("/repository/wp-docker/v2/app/blobs/uploads", "x", Map.of()).status()).isEqualTo(400);
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> policy(String name) {
        return Map.of("storage", Map.of("writePolicy", name));
    }

    private static String policyOf(JsonNode attributes) {
        assertThat(attributes.has("writePolicy")).as("one place for the setting").isFalse();
        return attributes.at("/storage/writePolicy").asText();
    }

    private Response update(String repository, Map<String, Object> attributes) {
        return putJson("/api/v1/repositories/" + repository, Map.of("online", true, "attributes", attributes));
    }

    private static Consumer<Response> refusedReplacement(String repository) {
        return refused("Repository does not allow updating assets: " + repository);
    }

    private static Consumer<Response> refusedAsReadOnly(String repository) {
        return refused("Repository is read only: " + repository);
    }

    /** What Maven ({@code detail}) and npm ({@code error}) print. */
    private static Consumer<Response> refused(String message) {
        return response -> {
            assertThat(response.status()).as(response.body()).isEqualTo(400);
            assertThat(response.contentType()).as("Maven compares the whole value")
                    .isEqualTo("application/problem+json");
            assertThat(response.json().path("detail").asText()).startsWith(message);
            assertThat(response.json().path("error").asText()).startsWith(message);
        };
    }

    private static Consumer<Response> refusedThroughRest(String repository) {
        return response -> {
            assertThat(response.status()).as(response.body()).isEqualTo(400);
            assertThat(response.body()).contains("Repository does not allow updating assets: " + repository);
        };
    }

    private Response publish(String repository, String version, String description) {
        return putJson("/repository/" + repository + "/pkg", Map.of(
                "name", "pkg",
                "dist-tags", Map.of("latest", version),
                "versions", Map.of(version, Map.of("name", "pkg", "version", version, "description", description)),
                "_attachments", Map.of("pkg-" + version + ".tgz", Map.of("data",
                        Base64.getEncoder().encodeToString(description.getBytes(StandardCharsets.UTF_8))))));
    }

    private String npmDescription(String repository) {
        String description = get("/repository/" + repository + "/pkg").json()
                .at("/versions/1.0.0/description").asText();
        assertThat(get("/repository/" + repository + "/-/pkg-1.0.0.tgz").body()).isEqualTo(description);
        return description;
    }

    private Response putManifest(String path, String manifest) {
        return put(path, manifest, "Content-Type", "application/vnd.docker.distribution.manifest.v2+json");
    }

    private static byte[] nupkg(String version) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry("Acme.Pkg.nuspec"));
                zip.write(("<package><metadata><id>Acme.Pkg</id><version>" + version + "</version>"
                        + "<authors>a</authors><description>d</description></metadata></package>")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
