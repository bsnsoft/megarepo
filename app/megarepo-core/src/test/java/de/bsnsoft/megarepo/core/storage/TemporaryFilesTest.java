package de.bsnsoft.megarepo.core.storage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TemporaryFilesTest {

    @TempDir
    private Path tmp;

    /** What the test runs in a process of its own. */
    public static final class OtherProcess {

        public static void main(String[] arguments) throws Exception {
            var files = new TemporaryFiles(Path.of(arguments[0]));
            Path file = files.create("s3-");
            Files.write(file, new byte[1000]);
            System.out.println(file);
            Thread.sleep(Duration.ofMinutes(5));
        }
    }

    @Test
    @DisplayName("the files of a process stay while it runs, and go when it was killed")
    void killedProcess() throws Exception {
        var process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp", System.getProperty("java.class.path"), OtherProcess.class.getName(), tmp.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        try (var files = new TemporaryFiles(tmp)) {
            Path theirs = Path.of(new BufferedReader(new InputStreamReader(process.getInputStream())).readLine());
            Path own = files.create("docker-upload-");
            // Its age says nothing: a transfer to S3 only reads the file.
            Files.setLastModifiedTime(theirs, daysAgo(30));

            assertThat(files.removeAbandoned()).isEqualTo(new TemporaryFiles.Removed(0, 0));
            assertThat(theirs).exists();

            process.destroyForcibly().waitFor();

            assertThat(files.removeAbandoned()).isEqualTo(new TemporaryFiles.Removed(1, 1000));
            assertThat(theirs.getParent()).doesNotExist();
            assertThat(own).exists();
            assertThat(entries()).as("a directory and a lock").hasSize(2);
        } finally {
            process.destroyForcibly();
        }
        assertThat(entries()).as("nothing stays after an orderly end").isEmpty();
    }

    @Test
    @DisplayName("two instances in one process leave each other alone")
    void sameProcess() throws IOException {
        try (var one = new TemporaryFiles(tmp); var other = new TemporaryFiles(tmp)) {
            Path file = one.create("s3-");
            assertThat(other.removeAbandoned().files()).isZero();
            assertThat(file).exists();
        }
    }

    /** They hold no lock, and one of them could still be running next to this one. */
    @Test
    @DisplayName("of what earlier versions have left behind, only old files go, and no file of anybody else")
    void earlierVersions() throws IOException {
        Path s3 = old("megarepo-s3-1234567890.tmp");
        Path docker = old("docker-upload-" + UUID.randomUUID() + "-1234567890.tmp");
        Path recent = Files.createFile(tmp.resolve("megarepo-s3-42.tmp"));
        List<Path> foreign = List.of(
                recent, old("megarepo-s3-backup.tar"), old("docker-upload-notes.tmp"), old("other.tmp"), old("megarepo-export.lock"));
        Path directory = Files.createDirectory(tmp.resolve("megarepo-s3-7.tmp"));
        Files.setLastModifiedTime(directory, daysAgo(2));

        try (var files = new TemporaryFiles(tmp)) {
            assertThat(files.removeAbandoned().files()).isEqualTo(2);
        }
        assertThat(s3).doesNotExist();
        assertThat(docker).doesNotExist();
        assertThat(foreign).allMatch(Files::exists);
        assertThat(directory).exists();
    }

    /** systemd-tmpfiles deletes what has not changed in /tmp for ten days. */
    @Test
    @DisplayName("a directory that somebody has deleted is created again, for nobody else to read")
    void directoryDeleted() throws IOException {
        try (var files = new TemporaryFiles(tmp)) {
            Files.delete(files.directory());

            assertThat(files.create("s3-")).exists();
            if (Files.getFileStore(tmp).supportsFileAttributeView("posix")) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(files.directory())))
                        .isEqualTo("rwx------");
            }
        }
    }

    private Path old(String name) throws IOException {
        Path file = Files.createFile(tmp.resolve(name));
        return Files.setLastModifiedTime(file, daysAgo(2));
    }

    private static FileTime daysAgo(int days) {
        return FileTime.from(Instant.now().minus(Duration.ofDays(days)));
    }

    private List<Path> entries() throws IOException {
        try (Stream<Path> entries = Files.list(tmp)) {
            return entries.toList();
        }
    }
}
