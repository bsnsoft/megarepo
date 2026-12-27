package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.database.entity.AdvisoryAffectedEntity;
import de.bsnsoft.megarepo.database.entity.AdvisoryEntity;
import de.bsnsoft.megarepo.database.repository.AdvisoryAffectedJpaRepository;
import de.bsnsoft.megarepo.database.repository.AdvisoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * To NuGet, {@code My.Package 1.0-Beta+build.7} and {@code my.package 1.0.0-beta} are the same
 * version of the same package. Whatever a client calls it, it gets, replaces, deletes and is
 * refused the same one.
 */
class NugetSpellingEndToEndTest extends HostedRepositoryTestBase {

    @Autowired private RepositoryJpaRepository repositories;
    @Autowired private ComponentJpaRepository components;
    @Autowired private AssetJpaRepository assets;
    @Autowired private AdvisoryJpaRepository advisories;
    @Autowired private AdvisoryAffectedJpaRepository affected;

    @ParameterizedTest
    @ValueSource(strings = {"ALLOW", "ALLOW_ONCE"})
    @DisplayName("a version is published once, whatever it is called the second time")
    void push(String writePolicy) {
        String repository = "nuget-push-" + writePolicy.toLowerCase().replace('_', '-');
        createHosted(repository, "nuget", Map.of("storage", Map.of("writePolicy", writePolicy)));
        assertThat(push(repository, "My.Package", "1.0.0-Beta")).isEqualTo(201);

        assertThat(push(repository, "My.Package", "1.0.0-Beta")).isEqualTo(409);
        assertThat(push(repository, "my.package", "1.0.0-beta")).isEqualTo(409);
        assertThat(push(repository, "MY.PACKAGE", "1.0-BETA")).isEqualTo(409);
        assertThat(push(repository, "My.Package", "1.0.0.0-Beta+build.7")).isEqualTo(409);
        assertThat(push(repository, "My.Package", "01.0.0-Beta")).isEqualTo(409);

        assertThat(components.countByRepositoryId(id(repository))).isEqualTo(1);
        assertThat(versions(repository, "My.Package")).containsExactly("1.0.0-beta");
        assertThat(push(repository, "My.Package", "1.0.0")).as("another version").isEqualTo(201);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Pkg/1.0.0-Beta", "pkg/1.0.0-beta", "PKG/1.0-BETA", "Pkg/1.0.0.0-Beta%2Bbuild.7",
            "Pkg/1.0.0-Beta+build.7"})
    @DisplayName("a version is deleted, whatever it is called")
    void deleteVersion(String spelling) {
        String repository = "nuget-delete-" + UUID.randomUUID();
        createHosted(repository, "nuget", Map.of());
        assertThat(push(repository, "Pkg", "1.0.0-Beta+build.1")).isEqualTo(201);
        assertThat(push(repository, "Pkg", "1.0.0")).isEqualTo(201);

        assertThat(delete("/repository/" + repository + "/api/v2/package/" + spelling).status()).isEqualTo(200);

        assertThat(versions(repository, "pkg")).containsExactly("1.0.0");
        assertThat(assets.countByRepositoryId(id(repository))).as("package and manifest of the other one").isEqualTo(2);
        assertThat(delete("/repository/" + repository + "/api/v2/package/" + spelling).status()).isEqualTo(404);
        assertThat(push(repository, "pkg", "1.0.0-beta")).as("can be published again").isEqualTo(201);
    }

    /** The package can be deleted by its path, in the web UI for example. Its component stays then. */
    @Test
    @DisplayName("publishing it again under another name does not make two versions of it")
    void oneComponent() {
        createHosted("nuget-again", "nuget", Map.of());
        assertThat(push("nuget-again", "Pkg", "1.0.0-Beta")).isEqualTo(201);
        assertThat(delete("/repository/nuget-again/v3-flatcontainer/pkg/1.0.0-beta/pkg.1.0.0-beta.nupkg").status())
                .isEqualTo(200);

        assertThat(push("nuget-again", "pkg", "1.0.0-beta")).isEqualTo(201);

        assertThat(components.countByRepositoryId(id("nuget-again"))).isEqualTo(1);
        JsonNode index = get("/repository/nuget-again/v3/registrations/pkg/index.json").json();
        assertThat(index.at("/items/0/count").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("a version is found and downloaded, whatever it is called, also through a group")
    void read() {
        createHosted("nuget-read", "nuget", Map.of());
        createRepository("nuget-read-group", "nuget", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("nuget-read"))));
        assertThat(push("nuget-read", "Read.Me", "1.0.0-Beta")).isEqualTo(201);
        assertThat(push("nuget-read", "Read.Me", "2.1.0")).isEqualTo(201);

        for (String repository : List.of("nuget-read", "nuget-read-group")) {
            for (String path : List.of(
                    "v3-flatcontainer/read.me/1.0.0-beta/read.me.1.0.0-beta.nupkg",
                    "v3-flatcontainer/Read.Me/1.0.0-Beta/Read.Me.1.0.0-Beta.nupkg",
                    "v3-flatcontainer/read.me/1.0-beta/read.me.1.0-beta.nupkg",
                    "v3-flatcontainer/read.me/1.0.0-beta+build.7/read.me.1.0.0-beta+build.7.nupkg",
                    "v3-flatcontainer/read.me/1.0.0-beta%2Bbuild.7/read.me.1.0.0-beta%2Bbuild.7.nupkg",
                    "v3-flatcontainer/read.me/1.0.0-beta/read.me.1.0-Beta.nupkg",
                    "v3-flatcontainer/Read.Me/1.0-Beta/Read.Me.nuspec",
                    "v3-flatcontainer/read.me/2.1/read.me.2.1.nupkg",
                    "v3-flatcontainer/Read.Me/index.json",
                    "v3/registrations/Read.Me/index.json",
                    "v3/registrations/Read.Me/1.0-BETA.json",
                    "v3/registrations/read.me/2.1.0.0.json")) {
                assertThat(get("/repository/" + repository + "/" + path).status())
                        .as("%s through %s", path, repository).isEqualTo(200);
            }
        }
        for (String path : List.of(
                "Packages(Id='read.me',Version='1.0-BETA')",
                "Packages(Id='READ.ME',Version='2.1.0.0')",
                "Packages(Id=%27Read.Me%27,Version=%271.0.0-Beta+build.7%27)",
                "Packages(Id=%27Read.Me%27,Version=%271.0.0-Beta%2Bbuild.7%27)")) {
            assertThat(get("/repository/nuget-read/" + path).status()).as(path).isEqualTo(200);
        }
        for (String path : List.of(
                "v3-flatcontainer/read.me/1.0.1/read.me.1.0.1.nupkg",
                "v3-flatcontainer/read.me/1.0.0/read.me.1.0.0.nupkg",
                "v3-flatcontainer/read.me/1.0.0-beta/read.me.2.1.0.nupkg",
                "v3/registrations/read.me/1.0.json")) {
            assertThat(get("/repository/nuget-read/" + path).status()).as(path).isEqualTo(404);
        }
    }

    @Test
    @DisplayName("the search ignores case, and shows the names the author has chosen")
    void search() {
        createHosted("nuget-search", "nuget", Map.of());
        assertThat(push("nuget-search", "Find.Me", "1.0.0-Beta")).isEqualTo(201);
        assertThat(push("nuget-search", "FIND.ME", "1.1")).isEqualTo(201);

        for (String query : List.of("find.me", "FIND.ME", "nd.M")) {
            JsonNode result = get("/repository/nuget-search/v3/search?q=" + query).json();
            assertThat(result.path("totalHits").asInt()).as(query).isEqualTo(1);
            assertThat(result.at("/data/0/version").asText()).isEqualTo("1.1.0");
            assertThat(result.at("/data/0/versions/0/version").asText()).isEqualTo("1.0.0-Beta");
        }
        assertThat(get("/repository/nuget-search/Search()?searchTerm='FIND'").body())
                .contains("<d:Version>1.1.0</d:Version>");
    }

    /** Both firewalls find the component by its path. A path they do not know was let through. */
    @Test
    @DisplayName("the firewall refuses a version, whatever it is called")
    void firewall() {
        createHosted("nuget-fw", "nuget", Map.of());
        createRepository("nuget-fw-group", "nuget", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("nuget-fw"))));
        assertThat(putJson("/api/v1/admin/firewall/repositories/" + id("nuget-fw"),
                Map.of("mode", "QUARANTINE", "confirmation", "QUARANTINE nuget-fw")).status()).isEqualTo(200);
        enforcement(true);
        try {
            // What was there before the firewall is served, so the package comes after it.
            assertThat(push("nuget-fw", "Evil.Spelling", "1.0.0-Beta")).isEqualTo(201);
            advisory("evil.spelling");
            for (String repository : List.of("nuget-fw", "nuget-fw-group")) {
                for (String path : List.of(
                        "evil.spelling/1.0.0-beta/evil.spelling.1.0.0-beta.nupkg",
                        "Evil.Spelling/1.0.0-Beta/Evil.Spelling.1.0.0-Beta.nupkg",
                        "evil.spelling/1.0-beta/evil.spelling.1.0-beta.nupkg",
                        "%65vil.spelling/1.0.0-beta/evil.spelling.1.0.0-beta.nupkg",
                        "evil.spelling/1.0.0-beta+x/evil.spelling.1.0.0-beta+x.nupkg")) {
                    assertThat(get("/repository/" + repository + "/v3-flatcontainer/" + path).status())
                            .as("%s through %s", path, repository).isEqualTo(403);
                }
            }
        } finally {
            enforcement(false);
        }
    }

    // ------------------------------------------------------------------ helpers

    private int push(String repository, String id, String version) {
        return put("/repository/" + repository + "/api/v2/package", nupkg(id, version)).status();
    }

    private List<String> versions(String repository, String id) {
        JsonNode versions = get("/repository/" + repository + "/v3-flatcontainer/" + id + "/index.json")
                .json().path("versions");
        return versions.valueStream().map(JsonNode::asText).toList();
    }

    private UUID id(String repository) {
        return repositories.findByName(repository).orElseThrow().getId();
    }

    private void enforcement(boolean enabled) {
        assertThat(putJson("/api/v1/admin/firewall/enforcement",
                Map.of("enabled", enabled, "confirmation", "ENABLE ENFORCEMENT")).status()).isEqualTo(200);
    }

    private void advisory(String name) {
        AdvisoryEntity advisory = new AdvisoryEntity();
        advisory.setId("GHSA-nuget-" + name);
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
        range.setPurlType("nuget");
        range.setPurlName(name);
        range.setVersionRange(">=0, <9");
        range.setIntroduced("0");
        range.setFixed("9");
        affected.saveAndFlush(range);
    }
}
