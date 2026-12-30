package de.bsnsoft.megarepo.app.hosted;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What build tools make of an error. The requests are recorded from the tools, see
 * {@code test-projects/clients}, which runs the tools themselves.
 */
class ClientErrorsEndToEndTest extends HostedRepositoryTestBase {

    /** {@code Accept} of Maven 3.10.3 and 4.0.0-rc-7. */
    private static final String MAVEN = "application/problem+json,*/*";

    @ParameterizedTest
    @ValueSource(strings = {"HOSTED", "GROUP"})
    @DisplayName("a file that is not there is no problem report to Maven, which would give up deploying")
    void missingFileForMaven(String type) {
        String name = "errors-m2-" + type.toLowerCase();
        createHosted(name + "-member", "maven2", Map.of());
        createRepository(name, "maven2", type,
                type.equals("GROUP") ? Map.of("group", Map.of("memberNames", List.of(name + "-member"))) : Map.of());

        for (String path : new String[] {"org/acme/new/maven-metadata.xml", ".meta/prefixes.txt"}) {
            Response missing = get("/repository/" + name + "/" + path, "Accept", MAVEN);

            assertThat(missing.status()).isEqualTo(404);
            assertThat(missing.contentType()).as(path).isEqualTo("application/json");
        }
    }
}
