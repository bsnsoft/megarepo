package de.bsnsoft.megarepo.format.npm.registry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarball;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class NpmManifestTest {

    private static final NpmTarball PLAIN = new NpmTarball(new byte[0], false, false);
    private static final NpmTarball NATIVE = new NpmTarball(new byte[0], true, true);

    @Test
    void keepsWhatAnInstallationNeeds() throws Exception {
        String json = """
                {"name":"p","version":"1.0.0",
                 "dependencies":{"a":"^1"},"devDependencies":{"b":"1"},"optionalDependencies":{"c":"1"},
                 "peerDependencies":{"d":"*"},"peerDependenciesMeta":{"d":{"optional":true}},
                 "bin":{"x":"x.js"},"engines":{"node":">=18"},"os":["linux"],"cpu":["x64"],"libc":["glibc"],
                 "exports":{".":"./i.js"},"custom":{"kept":[1,null,true]}}
                """;

        assertThat(prepare(json, PLAIN)).isEqualTo(new ObjectMapper().readValue(json, Map.class));
    }

    @Test
    void dropsWhatTheRegistryOwns() throws Exception {
        assertThat(prepare("""
                {"name":"p","dist":{"tarball":"http://elsewhere/p.tgz"},"readme":"# p","deprecated":"x",
                 "readmeFilename":"README.md"}
                """, PLAIN))
                .isEqualTo(Map.of("name", "p", "readmeFilename", "README.md"));
    }

    @Test
    void normalizesARawPackageJson() throws Exception {
        assertThat(prepare("{\"name\":\"@acme/tool\",\"bin\":\"cli.js\",\"bundledDependencies\":[\"a\"]}", PLAIN))
                .containsEntry("bin", Map.of("tool", "cli.js"))
                .containsEntry("bundleDependencies", List.of("a"))
                .doesNotContainKey("bundledDependencies");
    }

    @Test
    void flagsInstallScripts() throws Exception {
        assertThat(prepare("{\"scripts\":{\"postinstall\":\"node x\"}}", null)).containsEntry("hasInstallScript", true);
        assertThat(prepare("{\"gypfile\":true}", null)).containsEntry("hasInstallScript", true);
        assertThat(prepare("{}", NATIVE))
                .containsEntry("hasInstallScript", true)
                .containsEntry("_hasShrinkwrap", true);

        assertThat(prepare("{\"scripts\":{\"test\":\"x\",\"install\":\"\"}}", PLAIN)).doesNotContainKey("hasInstallScript");
        assertThat(prepare("{\"gypfile\":false}", NATIVE)).doesNotContainKey("hasInstallScript");
    }

    @Test
    void replacesCharactersPostgresCannotStore() throws Exception {
        assertThat(prepare("{\"a\\u0000b\":[\"x\\u0000y\",\"\\ud800!\",\"\\ud83d\\ude00\"]}", PLAIN))
                .isEqualTo(Map.of("ab", List.of("xy", "\ufffd!", "\ud83d\ude00")));
    }

    private static Map<String, Object> prepare(String json, NpmTarball tarball) throws Exception {
        return NpmManifest.prepare((ObjectNode) new ObjectMapper().readTree(json), tarball);
    }
}
