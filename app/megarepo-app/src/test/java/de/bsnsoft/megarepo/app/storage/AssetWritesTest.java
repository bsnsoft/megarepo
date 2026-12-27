package de.bsnsoft.megarepo.app.storage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Only the asset store creates and deletes assets and blobs.
 *
 * <p>Each format did so itself once, and each had its own way of ending with a row without a file
 * or a file without a row. The formats cannot reach the blob stores, because their modules do not
 * depend on the storage module; the database they can reach.
 */
class AssetWritesTest {

    /** {@code ./gradlew test} runs in the directory of the module. */
    private static final Path MODULES = Path.of("..").toAbsolutePath().normalize();

    private static final Pattern STATEMENT = Pattern.compile(
            "INSERT INTO assets\\b|DELETE FROM assets\\b|DELETE FROM AssetEntity\\b|SET [^;\"]*\\bblob_?ref\\s*=",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REPOSITORY = Pattern.compile("\\bAssetJpaRepository\\s+(\\w+)\\s*[;,)]");

    @Test
    @DisplayName("no other class creates, deletes or refills assets")
    void oneWriter() throws IOException {
        try (Stream<Path> files = Files.walk(MODULES)) {
            List<String> writers = files
                    .filter(file -> file.toString().endsWith(".java") && file.toString().contains("/src/main/java/"))
                    .filter(file -> writesAssets(read(file)))
                    .map(file -> file.getFileName().toString())
                    .toList();
            assertThat(writers).containsExactly("AssetRows.java");
        }
    }

    private static boolean writesAssets(String source) {
        if (STATEMENT.matcher(source).find()) {
            return true;
        }
        Matcher repository = REPOSITORY.matcher(source);
        while (repository.find()) {
            if (Pattern.compile("\\b" + repository.group(1) + "\\s*\\.(save|delete)").matcher(source).find()) {
                return true;
            }
        }
        return false;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
