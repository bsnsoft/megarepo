package de.bsnsoft.megarepo.app.hosted;

import com.fasterxml.jackson.databind.JsonNode;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Metadata served by a group points to the group. A client has credentials for the repository
 * it is configured with, and pnpm sends them nowhere else: with guest access switched off, a
 * link to a member is a 401.
 */
class GroupUrlsEndToEndTest extends HostedRepositoryTestBase {

    @Autowired private RepositoryJpaRepository repositories;

    @Test
    @DisplayName("npm: two members with the same package in different versions")
    void npm() {
        createHosted("gu-npm-a", "npm", Map.of());
        createHosted("gu-npm-b", "npm", Map.of());
        group("gu-npm", "npm", "gu-npm-a", "gu-npm-b");
        publish("gu-npm-a", "shared", "1.0.0");
        publish("gu-npm-b", "shared", "2.0.0");
        publish("gu-npm-b", "@acme/only-b", "1.0.0");

        JsonNode dist = get("/repository/gu-npm/shared").json().at("/versions/1.0.0/dist");
        assertThat(dist.path("tarball").asText()).endsWith("/repository/gu-npm/-/shared-1.0.0.tgz");
        assertThat(get(pathOf(dist.path("tarball"))).status()).isEqualTo(200);

        // The version only the second member has, as a lock file may name it.
        assertThat(get("/repository/gu-npm/-/shared-2.0.0.tgz").body())
                .isEqualTo(get("/repository/gu-npm-b/-/shared-2.0.0.tgz").body());
        JsonNode scoped = get("/repository/gu-npm/@acme%2fonly-b").json().at("/versions/1.0.0/dist/tarball");
        assertThat(scoped.asText()).endsWith("/repository/gu-npm/@acme/only-b/-/only-b-1.0.0.tgz");
        assertThat(get(pathOf(scoped)).status()).isEqualTo(200);

        // Asked directly, a member names itself, and a lock file with that address stays valid.
        JsonNode direct = get("/repository/gu-npm-a/shared").json().at("/versions/1.0.0/dist");
        assertThat(direct.path("tarball").asText()).endsWith("/repository/gu-npm-a/-/shared-1.0.0.tgz");
        assertThat(get(pathOf(direct.path("tarball"))).status()).isEqualTo(200);
        assertThat(direct.path("integrity")).isEqualTo(dist.path("integrity"));
        assertThat(direct.path("shasum")).isEqualTo(dist.path("shasum"));
    }

    @Test
    @DisplayName("npm: a proxy behind the group")
    void npmProxy() {
        createHosted("gu-npm-upstream", "npm", Map.of());
        publish("gu-npm-upstream", "proxied", "1.0.0");
        proxy("gu-npm-proxy", "npm", "/repository/gu-npm-upstream/");
        group("gu-npm-proxied", "npm", "gu-npm-proxy");

        for (String asked : List.of("gu-npm-proxied", "gu-npm-proxy", "gu-npm-proxied")) {
            JsonNode tarball = get("/repository/" + asked + "/proxied").json().at("/versions/1.0.0/dist/tarball");
            assertThat(tarball.asText()).contains("/repository/" + asked + "/");
            assertThat(get(pathOf(tarball)).status()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("NuGet: registrations, search and the V2 feed, hosted")
    void nuget() {
        createHosted("gu-nuget-a", "nuget", Map.of());
        createHosted("gu-nuget-b", "nuget", Map.of());
        group("gu-nuget", "nuget", "gu-nuget-a", "gu-nuget-b");
        put("/repository/gu-nuget-a/api/v2/package", nupkg("Other.Pkg", "1.0.0"));
        put("/repository/gu-nuget-b/api/v2/package", nupkg("Acme.Pkg", "1.0.0"));

        nugetLinks("gu-nuget", "/v3/registrations/acme.pkg/index.json");
        nugetLinks("gu-nuget", "/v3/registrations/acme.pkg/1.0.0.json");
        nugetLinks("gu-nuget", "/v3/search?q=other");
        nugetLinks("gu-nuget", "/FindPackagesById()?id='Other.Pkg'");
        nugetLinks("gu-nuget-b", "/v3/registrations/acme.pkg/index.json");
    }

    @Test
    @DisplayName("NuGet: a proxy caches registrations, whoever asked first")
    void nugetProxy() {
        createHosted("gu-nuget-upstream", "nuget", Map.of());
        put("/repository/gu-nuget-upstream/api/v2/package", nupkg("Acme.Pkg", "1.0.0"));
        put("/repository/gu-nuget-upstream/api/v2/package", nupkg("Other.Pkg", "1.0.0"));
        proxy("gu-nuget-proxy", "nuget", "/repository/gu-nuget-upstream/index.json");
        group("gu-nuget-proxied", "nuget", "gu-nuget-proxy");

        for (String asked : List.of("gu-nuget-proxied", "gu-nuget-proxy", "gu-nuget-proxied")) {
            nugetLinks(asked, "/v3/registrations/acme.pkg/index.json");
        }
        for (String asked : List.of("gu-nuget-proxy", "gu-nuget-proxied", "gu-nuget-proxy")) {
            nugetLinks(asked, "/v3/registrations/other.pkg/index.json");
            nugetLinks(asked, "/v3/search?q=other");
        }
    }

    @Test
    @DisplayName("PyPI links are relative, so they stay in the group by themselves")
    void pypi() {
        createHosted("gu-pypi-a", "pypi", Map.of());
        group("gu-pypi", "pypi", "gu-pypi-a");
        postForm("/repository/gu-pypi-a/", "acme-1.0.tar.gz", Map.of(
                ":action", "file_upload", "name", "acme", "version", "1.0", "content", "x".getBytes()));

        assertThat(get("/repository/gu-pypi/simple/acme/").body()).contains("href=\"../../packages/acme-1.0.tar.gz");
        assertThat(get("/repository/gu-pypi/packages/acme-1.0.tar.gz").status()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ helpers

    /** Every link of the document stays in the repository that was asked, and leads somewhere. */
    private void nugetLinks(String repository, String path) {
        Response response = get("/repository/" + repository + path);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        List<String> links = new ArrayList<>();
        Pattern.compile("http://localhost:\\d+(/repository/[^\"'<\\s]+)").matcher(response.body())
                .results().forEach(match -> links.add(match.group(1)));

        assertThat(links).as(response.body()).isNotEmpty()
                .allSatisfy(link -> assertThat(link).startsWith("/repository/" + repository + "/"));
        links.stream().filter(link -> link.endsWith(".nupkg") || link.endsWith(".json"))
                .forEach(link -> assertThat(get(link).status()).as(link).isEqualTo(200));
    }

    private void group(String name, String format, String... members) {
        createRepository(name, format, "GROUP", Map.of("group", Map.of("memberNames", List.of(members))));
    }

    /** Stored directly: the API takes no upstream on this machine. */
    private void proxy(String name, String format, String upstream) {
        RepositoryEntity proxy = new RepositoryEntity();
        proxy.setName(name);
        proxy.setFormat(format);
        proxy.setType("PROXY");
        proxy.setOnline(true);
        proxy.setBlobStoreName("default");
        proxy.setAttributes(Map.of("proxy", Map.of("remoteUrl", url(upstream))));
        proxy.setCreatedAt(Instant.now());
        proxy.setUpdatedAt(Instant.now());
        repositories.saveAndFlush(proxy);
    }

    private void publish(String repository, String name, String version) {
        Map<String, Object> manifest = Map.of("name", name, "version", version);
        assertThat(putJson("/repository/" + repository + "/" + name.replace("/", "%2f"), Map.of(
                "name", name,
                "dist-tags", Map.of("latest", version),
                "versions", Map.of(version, manifest),
                "_attachments", Map.of(name + "-" + version + ".tgz",
                        Map.of("data", Base64.getEncoder().encodeToString(tarball(manifest)))))).status())
                .isEqualTo(201);
    }

    private static String pathOf(JsonNode url) {
        return url.asText().replaceFirst("^http://[^/]+", "");
    }
}
