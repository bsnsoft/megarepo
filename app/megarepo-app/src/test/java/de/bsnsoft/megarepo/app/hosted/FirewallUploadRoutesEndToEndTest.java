package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.core.firewall.FirewallQuarantineReason;
import de.bsnsoft.megarepo.core.firewall.FirewallQuarantineResolution;
import de.bsnsoft.megarepo.core.firewall.FirewallQuarantineState;
import de.bsnsoft.megarepo.database.entity.AdvisoryAffectedEntity;
import de.bsnsoft.megarepo.database.entity.AdvisoryEntity;
import de.bsnsoft.megarepo.database.entity.FirewallQuarantineEntity;
import de.bsnsoft.megarepo.database.repository.AdvisoryAffectedJpaRepository;
import de.bsnsoft.megarepo.database.repository.AdvisoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.FirewallQuarantineJpaRepository;
import de.bsnsoft.megarepo.database.repository.FirewallViolationJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The repository firewall on every way an artifact can take into a hosted repository.
 *
 * <p>{@code FirewallUploadEndToEndTest} proves the verdict and its body on {@code mvn deploy},
 * where the request path happens to be the path of the stored file. With npm, PyPI and NuGet it
 * is not, and a REST upload has no such path at all, so none of them was judged. The two
 * questions asked of each here: is the upload refused, and is the repository afterwards exactly
 * what it was before — including an artifact of the same name that was already there.
 */
class FirewallUploadRoutesEndToEndTest extends HostedRepositoryTestBase {

    private static final Map<String, Object> ALLOW = Map.of("storage", Map.of("writePolicy", "ALLOW"));

    @Autowired private BlobStoreManager blobStores;
    @Autowired private AdvisoryJpaRepository advisories;
    @Autowired private AdvisoryAffectedJpaRepository affected;
    @Autowired private RepositoryJpaRepository repositories;
    @Autowired private AssetJpaRepository assets;
    @Autowired private ComponentJpaRepository components;
    @Autowired private FirewallViolationJpaRepository violations;
    @Autowired private FirewallQuarantineJpaRepository quarantine;

    @BeforeEach
    void arm() {
        enforcement(true);
    }

    @AfterEach
    void disarm() {
        enforcement(false);
    }

    // ------------------------------------------------------------------ refused everywhere

    @Test
    @DisplayName("npm publish and an uploaded tarball")
    void npm() {
        armed("fw-npm", "npm");
        advisory("npm", "@evil", "pkg");

        assertThat(publishNpm("fw-npm", "@evil/pkg", "1.0.0", "x")).satisfies(refused("pkg:npm/%40evil/pkg@1.0.0"))
                .satisfies(response -> assertThat(response.json().path("error").asText())
                        .as("npm prints this field").contains("GHSA-evil-pkg"));
        assertThat(postForm(rest("fw-npm"), "p.tgz", Map.of("file", npmTarball("@evil/pkg", "1.0.0", "x"))))
                .satisfies(refused("pkg:npm/%40evil/pkg@1.0.0"));

        assertThat(get("/repository/fw-npm/@evil%2fpkg").status()).isEqualTo(404);
        nothingStoredIn("fw-npm");
        assertThat(publishNpm("fw-npm", "good", "1.0.0", "x").status()).isEqualTo(201);
    }

    @Test
    @DisplayName("twine upload and an uploaded distribution")
    void pypi() {
        armed("fw-pypi", "pypi");
        advisory("pypi", null, "evil-pkg");

        assertThat(twine("fw-pypi", "Evil_Pkg", "1.0", "x")).satisfies(refused("pkg:pypi/evil-pkg@1.0"));
        assertThat(postForm(rest("fw-pypi"), "evil_pkg-1.0.tar.gz", Map.of("file", "x".getBytes())))
                .satisfies(refused("pkg:pypi/evil-pkg@1.0"));

        nothingStoredIn("fw-pypi");
        assertThat(twine("fw-pypi", "good", "1.0", "x").status()).isEqualTo(201);
    }

    @Test
    @DisplayName("nuget push and an uploaded package")
    void nuget() {
        armed("fw-nuget", "nuget");
        advisory("nuget", null, "evil.pkg");

        assertThat(put("/repository/fw-nuget/api/v2/package", nupkg("Evil.Pkg", "1.0.0")))
                .satisfies(refused("pkg:nuget/evil.pkg@1.0.0"));
        assertThat(postForm(rest("fw-nuget"), "p.nupkg", Map.of("file", nupkg("Evil.Pkg", "1.0.0"))))
                .satisfies(refused("pkg:nuget/evil.pkg@1.0.0"));

        nothingStoredIn("fw-nuget");
        assertThat(put("/repository/fw-nuget/api/v2/package", nupkg("Good.Pkg", "1.0.0")).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("mvn deploy and uploaded files")
    void maven() {
        armed("fw-maven", "maven2");
        advisory("maven", "org.evil", "pkg");

        assertThat(put("/repository/fw-maven/org/evil/pkg/1.0/pkg-1.0.jar", "x"))
                .satisfies(refused("pkg:maven/org.evil/pkg@1.0"));
        assertThat(postForm(rest("fw-maven"), "pkg.jar", Map.of(
                "groupId", "org.evil", "artifactId", "pkg", "version", "1.0", "generatePom", "true",
                "file", "x".getBytes()))).satisfies(refused("pkg:maven/org.evil/pkg@1.0"));

        nothingStoredIn("fw-maven");
        assertThat(put("/repository/fw-maven/org/good/pkg/1.0/pkg-1.0.jar", "x").status()).isEqualTo(201);
        assertThat(put("/repository/fw-maven/org/evil/pkg/maven-metadata.xml", "<metadata/>").status())
                .as("metadata is no component").isEqualTo(201);
    }

    @Test
    @DisplayName("raw files, which only their digest identifies")
    void raw() throws Exception {
        armed("fw-raw", "raw");
        hold("fw-raw", "evil file");

        assertThat(put("/repository/fw-raw/dir/f.txt", "evil file")).satisfies(refused("sha256:" + sha256("evil file")));
        assertThat(postForm(rest("fw-raw"), "f.txt", Map.of("directory", "dir", "file", "evil file".getBytes())))
                .satisfies(refused("sha256:" + sha256("evil file")));

        nothingStoredIn("fw-raw");
        assertThat(put("/repository/fw-raw/dir/f.txt", "good file").status()).isEqualTo(201);
        assertThat(put("/repository/fw-raw/dir/f.txt", "evil file").status()).isEqualTo(403);
        assertThat(get("/repository/fw-raw/dir/f.txt").body()).isEqualTo("good file");
    }

    @Test
    @DisplayName("through the writable member of a group, whose policy decides")
    void throughAGroup() {
        armed("fw-member", "npm");
        createRepository("fw-group", "npm", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("fw-member"), "writableMember", "fw-member")));
        advisory("npm", null, "evil-group-pkg");

        assertThat(publishNpm("fw-group", "evil-group-pkg", "1.0.0", "x"))
                .satisfies(refused("pkg:npm/evil-group-pkg@1.0.0"))
                .satisfies(response -> assertThat(response.json().path("error").asText())
                        .as("the developer knows the group, not the member").contains("fw-group"));
        nothingStoredIn("fw-member");
    }

    // ------------------------------------------------------------------ what was there stays

    @Test
    @DisplayName("a refused upload leaves the artifact it would have replaced untouched")
    void theReplacedArtifactSurvives() {
        for (String format : List.of("npm", "pypi", "maven2")) {
            armed("fw-keep-" + format, format);
        }
        assertThat(publishNpm("fw-keep-npm", "kept", "1.0.0", "first").status()).isEqualTo(201);
        assertThat(twine("fw-keep-pypi", "kept", "1.0", "first").status()).isEqualTo(201);
        assertThat(put("/repository/fw-keep-maven2/org/kept/kept/1.0/kept-1.0.jar", "first").status()).isEqualTo(201);
        JsonNode document = get("/repository/fw-keep-npm/kept").json();

        advisory("npm", null, "kept");
        advisory("pypi", null, "kept");
        advisory("maven", "org.kept", "kept");
        assertThat(publishNpm("fw-keep-npm", "kept", "1.0.0", "second", "beta").status()).isEqualTo(403);
        assertThat(twine("fw-keep-pypi", "kept", "1.0", "second").status()).isEqualTo(403);
        assertThat(put("/repository/fw-keep-maven2/org/kept/kept/1.0/kept-1.0.jar", "second").status()).isEqualTo(403);

        // Whether it may still be downloaded is the policy's business; switch it off to look.
        enforcement(false);
        assertThat(get("/repository/fw-keep-npm/kept").json())
                .as("manifest, checksums and dist-tags").isEqualTo(document);
        assertThat(get("/repository/fw-keep-npm/-/kept-1.0.0.tgz").status()).isEqualTo(200);
        assertThat(get("/repository/fw-keep-pypi/packages/kept-1.0.tar.gz").body()).isEqualTo("first");
        assertThat(get("/repository/fw-keep-maven2/org/kept/kept/1.0/kept-1.0.jar").body()).isEqualTo("first");
    }

    @Test
    @DisplayName("a refused raw file, whose digest is known only once it is stored, leaves no blob behind")
    void noBlobIsLeftBehind() throws Exception {
        armed("fw-blobs", "raw");
        hold("fw-blobs", "refused");
        long before = blobCount();

        assertThat(put("/repository/fw-blobs/f.txt", "refused").status()).isEqualTo(403);

        assertThat(blobCount()).isEqualTo(before);
    }

    @Test
    @DisplayName("through a group, the refusal names the member only to those who may know it")
    void namesThroughAGroup() throws Exception {
        armed("fw-secret", "npm");
        createRepository("fw-all", "npm", "GROUP", Map.of("group", Map.of(
                "memberNames", List.of("fw-secret"), "writableMember", "fw-secret")));
        advisory("npm", null, "evil-in-group");
        postJson("/api/v1/security/roles", Map.of("id", "fw-role", "name", "fw-role", "description", "",
                "privileges", List.of("nx-repository-view-npm-fw-all-*"), "roles", List.of()));
        postJson("/api/v1/security/users", Map.of("userId", "fw-user", "firstName", "F", "lastName", "W",
                "emailAddress", "fw@example.com", "password", "firewall-password", "status", "ACTIVE",
                "roles", List.of("fw-role")));

        Response administrator = publishNpm("fw-all", "evil-in-group", "1.0.0", "x");
        assertThat(administrator).satisfies(refused("pkg:npm/evil-in-group@1.0.0"));
        assertThat(administrator.body()).contains("'fw-secret' (via group 'fw-all')");

        byte[] document = JSON.writeValueAsBytes(Map.of("name", "evil-in-group",
                "dist-tags", Map.of("latest", "1.0.0"),
                "versions", Map.of("1.0.0", Map.of("name", "evil-in-group", "version", "1.0.0")),
                "_attachments", Map.of("evil-in-group-1.0.0.tgz", Map.of("data", Base64.getEncoder()
                        .encodeToString(tarball(Map.of("name", "evil-in-group", "version", "1.0.0")))))));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(URI.create(url("/repository/fw-all/evil-in-group")))
                            .header("Authorization", "Basic " + Base64.getEncoder()
                                    .encodeToString("fw-user:firewall-password".getBytes(StandardCharsets.UTF_8)))
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(document)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(403);
            assertThat(response.body()).contains("pkg:npm/evil-in-group@1.0.0", "from group 'fw-all'");
            assertThat(response.headers().map() + response.body()).doesNotContain("fw-secret");
        }
    }

    // ------------------------------------------------------------------ and nothing else changes

    @Test
    @DisplayName("with the master switch off, or the repository not in QUARANTINE, everything is accepted")
    void offMeansOff() {
        armed("fw-off", "npm");
        createHosted("fw-other", "npm", ALLOW);
        advisory("npm", null, "evil-but-off");
        long recorded = violations.count();

        assertThat(publishNpm("fw-other", "evil-but-off", "1.0.0", "x").status()).isEqualTo(201);
        enforcement(false);
        assertThat(publishNpm("fw-off", "evil-but-off", "1.0.0", "x").status()).isEqualTo(201);
        assertThat(violations.count()).isEqualTo(recorded);
    }

    @Test
    @DisplayName("an exempted component can be published")
    void releasedFromQuarantine() {
        armed("fw-released", "npm");
        advisory("npm", null, "released");
        assertThat(publishNpm("fw-released", "released", "1.0.0", "x").status()).isEqualTo(403);

        quarantineEntry("fw-released", "pkg:npm/released@1.0.0", FirewallQuarantineState.RELEASED);

        assertThat(publishNpm("fw-released", "released", "1.0.0", "x").status()).isEqualTo(201);
    }

    // ------------------------------------------------------------------ helpers

    /** The refusal, whichever shape the client asked for, names the component and is recorded. */
    private Consumer<Response> refused(String component) {
        return response -> {
            assertThat(response.status()).as(response.body()).isEqualTo(403);
            assertThat(response.body()).contains(component);
            assertThat(violations.findAll().stream().anyMatch(row -> component.equals(row.getPurl())
                    || quarantine.findAll().stream().anyMatch(held -> component.equals(held.getComponentKey()))))
                    .as("an operator can see it").isTrue();
        };
    }

    private void enforcement(boolean enabled) {
        assertThat(putJson("/api/v1/admin/firewall/enforcement",
                Map.of("enabled", enabled, "confirmation", "ENABLE ENFORCEMENT")).status()).isEqualTo(200);
    }

    private void armed(String repository, String format) {
        createHosted(repository, format, ALLOW);
        assertThat(putJson("/api/v1/admin/firewall/repositories/" + id(repository),
                Map.of("mode", "QUARANTINE", "confirmation", "QUARANTINE " + repository)).status()).isEqualTo(200);
    }

    private UUID id(String repository) {
        return repositories.findByName(repository).orElseThrow().getId();
    }

    private void nothingStoredIn(String repository) {
        assertThat(assets.countByRepositoryId(id(repository))).isZero();
        assertThat(components.countByRepositoryId(id(repository))).isZero();
    }

    private void advisory(String type, String namespace, String name) {
        AdvisoryEntity advisory = new AdvisoryEntity();
        advisory.setId("GHSA-" + type + "-" + (namespace == null ? "" : namespace.replaceAll("\\W", "") + "-") + name);
        if (type.equals("npm") && "@evil".equals(namespace)) {
            advisory.setId("GHSA-evil-pkg");
        }
        advisory.setSource("GHSA");
        advisory.setSummary("test");
        advisory.setSeverity("CRITICAL");
        advisory.setCvssScore(10.0);
        advisory.setPublished(Instant.now());
        advisory.setModified(Instant.now());
        advisory.setCreatedAt(Instant.now());
        advisory.setUpdatedAt(Instant.now());
        advisories.saveAndFlush(advisory);

        AdvisoryAffectedEntity range = new AdvisoryAffectedEntity();
        range.setAdvisoryId(advisory.getId());
        range.setPurlType(type);
        range.setPurlNamespace(namespace);
        range.setPurlName(name);
        range.setVersionRange(">=0, <9");
        range.setIntroduced("0");
        range.setFixed("9");
        affected.saveAndFlush(range);
    }

    private void hold(String repository, String content) throws Exception {
        quarantineEntry(repository, "sha256:" + sha256(content), FirewallQuarantineState.BLOCKED);
    }

    private void quarantineEntry(String repository, String key, FirewallQuarantineState state) {
        FirewallQuarantineEntity entry = quarantine
                .findByRepositoryIdAndComponentKey(id(repository), key).orElseGet(FirewallQuarantineEntity::new);
        entry.setRepositoryId(id(repository));
        entry.setRepositoryName(repository);
        entry.setComponentKey(key);
        entry.setState(state);
        entry.setReasonCode(FirewallQuarantineReason.EVALUATION_INCOMPLETE);
        entry.setResolution(state == FirewallQuarantineState.RELEASED
                ? FirewallQuarantineResolution.MANUAL_RELEASE : FirewallQuarantineResolution.MANUAL_BLOCK);
        entry.setDecidedAt(Instant.now());
        entry.setDecidedBy("test");
        quarantine.saveAndFlush(entry);
    }

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
    }

    private static String rest(String repository) {
        return "/api/v1/components/upload?repository=" + repository;
    }

    private Response publishNpm(String repository, String name, String version, String description) {
        return publishNpm(repository, name, version, description, "latest");
    }

    private Response publishNpm(String repository, String name, String version, String description, String tag) {
        return putJson("/repository/" + repository + "/" + name.replace("/", "%2f"), Map.of(
                "name", name,
                "dist-tags", Map.of(tag, version),
                "versions", Map.of(version, Map.of("name", name, "version", version, "description", description)),
                "_attachments", Map.of(name + "-" + version + ".tgz", Map.of("data", java.util.Base64.getEncoder()
                        .encodeToString(npmTarball(name, version, description))))));
    }

    private Response twine(String repository, String name, String version, String content) {
        return postForm("/repository/" + repository + "/", name + "-" + version + ".tar.gz", Map.of(
                ":action", "file_upload", "name", name, "version", version, "content", content.getBytes()));
    }

    private static byte[] npmTarball(String name, String version, String description) {
        return tarball(Map.of("name", name, "version", version, "description", description));
    }

    private long blobCount() throws Exception {
        try (var files = Files.walk(blobStores.directory("default").orElseThrow())) {
            return files.filter(file -> file.toString().endsWith(".bytes")).count();
        }
    }
}
