package de.bsnsoft.megarepo.format.npm.upload;

import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader.InvalidTarballException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NpmTarballReaderTest {

    private static final byte[] PACKAGE_JSON = "{\"name\":\"p\",\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8);

    private final NpmTarballReader reader = new NpmTarballReader();

    @Test
    void reportsShrinkwrapAndBindingGypOfThePackageItself() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("package/package.json", PACKAGE_JSON);
        entries.put("package/npm-shrinkwrap.json", "{}".getBytes());
        entries.put("package/binding.gyp", "{}".getBytes());

        assertThat(read(TestTarball.of(entries))).satisfies(tarball -> {
            assertThat(tarball.packageJson()).isEqualTo(PACKAGE_JSON);
            assertThat(tarball.shrinkwrap()).isTrue();
            assertThat(tarball.bindingGyp()).isTrue();
        });
    }

    @Test
    void ignoresTheFilesOfBundledDependencies() throws IOException {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        byte[] bundled = "{\"name\":\"bundled\"}".getBytes();
        // A long path is split; the name alone reads like the package's own package.json.
        TestTarball.write(tar, "package/node_modules/a-long-path", "bundled/package.json", bundled);
        TestTarball.write(tar, "", "package/node_modules/bundled/binding.gyp", bundled);
        TestTarball.write(tar, "", "package/node_modules/bundled/npm-shrinkwrap.json", bundled);
        TestTarball.write(tar, "", "package/package.json", PACKAGE_JSON);

        assertThat(read(TestTarball.gzip(tar.toByteArray()))).satisfies(tarball -> {
            assertThat(tarball.packageJson()).isEqualTo(PACKAGE_JSON);
            assertThat(tarball.shrinkwrap()).isFalse();
            assertThat(tarball.bindingGyp()).isFalse();
        });
    }

    @Test
    void aTarballCutOffBehindPackageJsonStillHasItsManifest() throws IOException {
        byte[] noise = new byte[200_000];
        new Random(1).nextBytes(noise);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("package/package.json", PACKAGE_JSON);
        entries.put("package/data.bin", noise);
        byte[] whole = TestTarball.of(entries);

        assertThat(read(Arrays.copyOf(whole, whole.length / 2)).packageJson()).isEqualTo(PACKAGE_JSON);
    }

    @Test
    void damagedArchivesAreInvalid() throws IOException {
        byte[] noise = new byte[200_000];
        new Random(1).nextBytes(noise);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("package/data.bin", noise);
        entries.put("package/package.json", PACKAGE_JSON);
        byte[] whole = TestTarball.of(entries);

        for (byte[] damaged : new byte[][] {
                "no gzip".getBytes(), new byte[0], Arrays.copyOf(whole, whole.length / 2),
                TestTarball.gzip(new byte[] {1, 2, 3}).clone()}) {
            try {
                assertThat(reader.read(new ByteArrayInputStream(damaged))).isEmpty();
            } catch (InvalidTarballException expected) {
                // Either answer says that these bytes have no manifest.
            }
        }
    }

    @Test
    void aFailingStreamIsNotTheTarballsFault() {
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset");
            }
        };
        assertThatThrownBy(() -> reader.read(failing))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(InvalidTarballException.class);
    }

    private NpmTarball read(byte[] tarball) throws IOException {
        return reader.read(new ByteArrayInputStream(tarball)).orElseThrow();
    }
}
