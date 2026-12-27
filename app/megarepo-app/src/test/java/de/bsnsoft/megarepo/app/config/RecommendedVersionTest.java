package de.bsnsoft.megarepo.app.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Users are told to run one released version, the same one everywhere, and never
 * {@code latest}: with that tag any restart may install a new version and migrate the
 * database, without anybody having decided it or made a backup.
 *
 * <p>{@code tools/set-release-version.sh} changes all places at once.
 */
class RecommendedVersionTest {

    private static final Path ROOT = Path.of("../..").toAbsolutePath().normalize();

    /** Whatever names an image to run: a literal tag, or the default of a variable. */
    private static final Pattern IMAGE = Pattern.compile("bsnsoft/megarepo:(?:\\$\\{MEGAREPO_VERSION:-)?([\\w.-]+)");
    private static final Pattern VARIABLE = Pattern.compile("MEGAREPO_VERSION=([\\w.-]+)");
    private static final Pattern CHART = Pattern.compile("(?m)^appVersion: \"([^\"]+)\"");

    @Test
    @DisplayName("Compose file, Helm chart and docs recommend the same released version")
    void oneVersionEverywhere() throws IOException {
        List<Path> files = new ArrayList<>(Stream.of("README.md", "DOCKER_README.md", ".env.example",
                "docker-compose.prod.yml", "app/helm/megarepo/Chart.yaml").map(ROOT::resolve).toList());
        try (Stream<Path> docs = Files.list(ROOT.resolve("docs"))) {
            // The checklist explains the tags that a build produces, "latest" among them.
            docs.filter(file -> file.toString().endsWith(".md") && !file.endsWith("release-checklist.md"))
                    .forEach(files::add);
        }

        Map<String, List<String>> filesByVersion = new TreeMap<>();
        for (Path file : files) {
            String text = Files.readString(file);
            Stream.of(IMAGE, VARIABLE, CHART)
                    .flatMap(pattern -> pattern.matcher(text).results())
                    .forEach(match -> filesByVersion
                            .computeIfAbsent(match.group(1), version -> new ArrayList<>())
                            .add(ROOT.relativize(file).toString()));
        }

        assertThat(filesByVersion).hasSize(1);
        assertThat(filesByVersion.keySet().iterator().next()).matches("\\d+\\.\\d+\\.\\d+(-[a-z0-9.]+)?");
        assertThat(filesByVersion.values().iterator().next())
                .contains("docker-compose.prod.yml", "app/helm/megarepo/Chart.yaml", ".env.example");
    }

    @Test
    @DisplayName("the chart installs the version it belongs to unless told otherwise")
    void chartDefaultsToItsVersion() throws IOException {
        assertThat(Files.readString(ROOT.resolve("app/helm/megarepo/values.yaml"))).contains("\n  tag: \"\"\n");
        assertThat(Files.readString(ROOT.resolve("app/helm/megarepo/templates/deployment.yaml")))
                .contains("{{ .Values.image.tag | default .Chart.AppVersion }}");
    }
}
