package de.bsnsoft.megarepo.security.setup;

import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.InstanceSecretEntity;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.service.PasswordChangedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * What a start does to the {@code admin} account, for every state the database can be
 * in. Two rules outrank the rest: a password somebody chose is never touched, and no
 * password ever reaches the log.
 */
@ExtendWith(OutputCaptureExtension.class)
class AdminPasswordSetupTest {

    /** The hash V3 seeds, i.e. what an installation nobody secured holds. */
    private static final String SHIPPED_HASH = "$2a$10$PA.MVRspi1fFbheoNZtGOOTeOY9Q2LiaHZKbkWRORPF5wvvpKHhQS";

    private static final String CONFIGURED = "configured-by-the-operator";

    @TempDir
    Path dataDirectory;

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final UserJpaRepository users = mock(UserJpaRepository.class);
    private final InstanceSecretJpaRepository secrets = mock(InstanceSecretJpaRepository.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final Map<String, String> secretTable = new HashMap<>();
    private final UserEntity admin = new UserEntity();

    @BeforeEach
    void setUp() {
        admin.setUserId("admin");
        admin.setSource("default");
        lenient().when(users.findForUpdate("admin")).thenReturn(Optional.of(admin));
        lenient().when(secrets.insertIfAbsent(anyString(), anyString()))
                .thenAnswer(call -> secretTable.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null ? 1 : 0);
        lenient().when(secrets.findById(anyString())).thenAnswer(call -> {
            String name = call.getArgument(0);
            return Optional.ofNullable(secretTable.get(name)).map(value -> {
                InstanceSecretEntity entity = new InstanceSecretEntity();
                entity.setName(name);
                entity.setValue(value);
                return entity;
            });
        });
    }

    @Nested
    @DisplayName("new installation")
    class NewInstallation {

        @BeforeEach
        void asMigrated() {
            givenAdmin(AdminPasswordSetup.PENDING_HASH, UserStatus.CHANGE_PASSWORD);
        }

        @Test
        @DisplayName("a configured password is applied and needs no change")
        void appliesConfiguredPassword(CapturedOutput output) {
            start(CONFIGURED);

            assertThat(encoder.matches(CONFIGURED, admin.getPasswordHash())).isTrue();
            assertThat(admin.getStatus()).isEqualTo("ACTIVE");
            assertThat(passwordFile()).doesNotExist();
            assertThat(output).doesNotContain(CONFIGURED);
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", "  "})
        @DisplayName("without a setting a random password is written to the file, and has to be changed")
        void generatesPassword(String configured, CapturedOutput output) throws IOException {
            start(configured);

            String password = passwordInFile();
            assertThat(password).matches("([a-hjkmnp-z2-9]{4}-){5}[a-hjkmnp-z2-9]{4}");
            assertThat(encoder.matches(password, admin.getPasswordHash())).isTrue();
            assertThat(admin.getStatus()).isEqualTo("CHANGE_PASSWORD");
            assertThat(output).contains(passwordFile().toString()).doesNotContain(password);
        }

        @ParameterizedTest
        @ValueSource(strings = {"admin123", " admin123 ", "admin123\n"})
        @DisplayName("the old default as a setting counts as not set, with a warning")
        void ignoresPublishedPassword(String configured, CapturedOutput output) throws IOException {
            start(configured);

            assertThat(encoder.matches("admin123", admin.getPasswordHash())).isFalse();
            assertThat(encoder.matches(passwordInFile(), admin.getPasswordHash())).isTrue();
            assertThat(output)
                    .contains("megarepo.security.default-admin-password is set to the public default password")
                    .doesNotContain("admin123");
        }

        @Test
        @DisplayName("a password BCrypt cannot take does not stop the start")
        void ignoresOverlongPassword(CapturedOutput output) throws IOException {
            String overlong = "x".repeat(AdminPasswordSetup.MAX_PASSWORD_BYTES + 1);

            start(overlong);

            assertThat(encoder.matches(passwordInFile(), admin.getPasswordHash())).isTrue();
            assertThat(output).contains("is longer than 72 bytes").doesNotContain(overlong);
        }

        @Test
        @DisplayName("the file is readable by its owner only")
        void fileIsPrivate() throws IOException {
            assumePosix();
            Files.writeString(passwordFile(), "left over, world-readable");
            Files.setPosixFilePermissions(passwordFile(), PosixFilePermissions.fromString("rw-r--r--"));

            start("");

            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(passwordFile())))
                    .isEqualTo("rw-------");
            try (var files = Files.list(dataDirectory)) {
                assertThat(files).containsExactly(passwordFile());
            }
        }

        @Test
        @DisplayName("a data directory that does not exist yet is created")
        void createsDataDirectory() {
            dataDirectory = dataDirectory.resolve("not/there/yet");

            start("");

            assertThat(passwordFile()).exists();
        }

        /** The alternative would be an account with a password nobody has ever seen. */
        @Test
        @DisplayName("if the file cannot be written the start fails and the account stays pending")
        void failsWithoutFile() throws IOException {
            Path blocked = dataDirectory.resolve("a-file");
            Files.writeString(blocked, "");
            dataDirectory = blocked;

            assertThatThrownBy(() -> start(""))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("admin.password")
                    .hasMessageContaining("megarepo.security.default-admin-password");

            assertThat(admin.getPasswordHash()).isEqualTo(AdminPasswordSetup.PENDING_HASH);
            verify(users, never()).save(any());
            verify(transactionManager).rollback(any());
        }
    }

    @Nested
    @DisplayName("generated password not changed yet")
    class GeneratedPassword {

        private String generated;

        @BeforeEach
        void afterFirstStart() throws IOException {
            givenAdmin(AdminPasswordSetup.PENDING_HASH, UserStatus.CHANGE_PASSWORD);
            start("");
            generated = passwordInFile();
        }

        @Test
        @DisplayName("a restart keeps it and says where it is")
        void restartKeepsIt(CapturedOutput output) throws IOException {
            String hash = admin.getPasswordHash();

            start("");

            assertThat(admin.getPasswordHash()).isEqualTo(hash);
            assertThat(passwordInFile()).isEqualTo(generated);
            assertThat(output).contains("still has its generated initial password. It is in " + passwordFile());
            assertThat(output).doesNotContain(generated);
        }

        @Test
        @DisplayName("a second instance with its own data directory does not generate another one")
        void secondInstance(CapturedOutput output) {
            String hash = admin.getPasswordHash();
            dataDirectory = dataDirectory.resolve("second-instance");

            start("");

            assertThat(admin.getPasswordHash()).isEqualTo(hash);
            assertThat(passwordFile()).doesNotExist();
            assertThat(output).contains("in the data directory of the instance that generated it");
        }

        @Test
        @DisplayName("setting the property replaces it, the way back in when the file is lost")
        void configuredPasswordReplacesIt() {
            start(CONFIGURED);

            assertThat(encoder.matches(CONFIGURED, admin.getPasswordHash())).isTrue();
            assertThat(admin.getStatus()).isEqualTo("ACTIVE");
            assertThat(passwordFile()).doesNotExist();
        }

        @Test
        @DisplayName("changing the password deletes the file")
        void changeDeletesFile() {
            setup("").onPasswordChanged(new PasswordChangedEvent("somebody-else"));
            assertThat(passwordFile()).exists();

            setup("").onPasswordChanged(new PasswordChangedEvent("admin"));
            assertThat(passwordFile()).doesNotExist();
        }

        /** The change went through another instance, which could not reach this file. */
        @Test
        @DisplayName("a file left over from before the change is deleted on the next start")
        void staleFileIsDeletedOnStart() {
            admin.setPasswordHash(encoder.encode("chosen-by-the-admin"));
            admin.setStatus("ACTIVE");

            start(CONFIGURED);

            assertThat(encoder.matches("chosen-by-the-admin", admin.getPasswordHash())).isTrue();
            assertThat(passwordFile()).doesNotExist();
        }

        @Test
        @DisplayName("the file survives if the change is rolled back")
        void rollbackKeepsFile() {
            doThrow(new IllegalStateException("commit failed")).when(transactionManager).commit(any());

            assertThatThrownBy(() -> start(CONFIGURED)).hasMessage("commit failed");

            assertThat(passwordFile()).exists();
        }
    }

    @Nested
    @DisplayName("existing installation with the shipped password")
    class ShippedPassword {

        @BeforeEach
        void asShipped() {
            givenAdmin(SHIPPED_HASH, UserStatus.CHANGE_PASSWORD);
        }

        @Test
        @DisplayName("a configured password is applied now")
        void appliesConfiguredPassword(CapturedOutput output) {
            start(CONFIGURED);

            assertThat(encoder.matches(CONFIGURED, admin.getPasswordHash())).isTrue();
            assertThat(admin.getStatus()).isEqualTo("ACTIVE");
            assertThat(output).doesNotContain(CONFIGURED).doesNotContain("SECURITY WARNING");
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "admin123"})
        @DisplayName("otherwise the login keeps working, with a warning on every start")
        void keepsLoginAndWarns(String configured, CapturedOutput output) {
            start(configured);
            start(configured);

            assertThat(admin.getPasswordHash()).isEqualTo(SHIPPED_HASH);
            assertThat(admin.getStatus()).isEqualTo("CHANGE_PASSWORD");
            assertThat(output.toString().split("SECURITY WARNING", -1)).hasSize(3);
            assertThat(output).doesNotContain("admin123");
            assertThat(passwordFile()).doesNotExist();
        }

        @Test
        @DisplayName("the change is required even if the status was edited back to ACTIVE")
        void requiresChangeAgain() {
            admin.setStatus("ACTIVE");

            start("");

            assertThat(admin.getStatus()).isEqualTo("CHANGE_PASSWORD");
        }

        @ParameterizedTest
        @ValueSource(strings = {"LOCKED", "DISABLED"})
        @DisplayName("an account somebody closed stays closed")
        void doesNotReopenAccount(String status) {
            admin.setStatus(status);

            start("");
            assertThat(admin.getStatus()).isEqualTo(status);

            start(CONFIGURED);
            assertThat(admin.getStatus()).isEqualTo(status);
            assertThat(encoder.matches(CONFIGURED, admin.getPasswordHash())).isTrue();
        }
    }

    @Nested
    @DisplayName("password chosen by an administrator")
    class ChosenPassword {

        @ParameterizedTest
        @ValueSource(strings = {"", "admin123", CONFIGURED})
        @DisplayName("is never touched, whatever is configured")
        void isNeverTouched(String configured, CapturedOutput output) {
            String hash = encoder.encode("chosen-by-the-admin");
            givenAdmin(hash, UserStatus.ACTIVE);

            start(configured);

            assertThat(admin.getPasswordHash()).isEqualTo(hash);
            assertThat(admin.getStatus()).isEqualTo("ACTIVE");
            verify(users, never()).save(any());
            assertThat(passwordFile()).doesNotExist();
            assertThat(output).doesNotContain("SECURITY WARNING");
        }

        @Test
        @DisplayName("is not touched either when it is the old default again, but there is a warning")
        void warnsAboutOldDefaultChosenAgain(CapturedOutput output) {
            String hash = encoder.encode("admin123");
            givenAdmin(hash, UserStatus.ACTIVE);

            start(CONFIGURED);

            assertThat(admin.getPasswordHash()).isEqualTo(hash);
            verify(users, never()).save(any());
            assertThat(output).contains("SECURITY WARNING");
        }

        @Test
        @DisplayName("an admin.password file MegaRepo did not write is left alone")
        void leavesForeignFileAlone() throws IOException {
            givenAdmin(encoder.encode("chosen-by-the-admin"), UserStatus.ACTIVE);
            Files.writeString(passwordFile(), "not ours");

            start("");

            assertThat(passwordFile()).exists();
        }
    }

    @Test
    @DisplayName("an account LDAP has taken over has no local password to secure")
    void ignoresLdapAccount(CapturedOutput output) {
        givenAdmin(SHIPPED_HASH, UserStatus.ACTIVE);
        admin.setSource("ldap");

        start(CONFIGURED);

        verify(users, never()).save(any());
        assertThat(output).doesNotContain("SECURITY WARNING");
    }

    @Test
    @DisplayName("an installation without an admin account starts")
    void startsWithoutAdminAccount() {
        lenient().when(users.findForUpdate("admin")).thenReturn(Optional.empty());

        start(CONFIGURED);

        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("generated passwords are long, random and easy to type")
    void randomPasswords() {
        Set<String> seen = new HashSet<>();
        SecureRandom random = new SecureRandom();
        for (int i = 0; i < 1000; i++) {
            String password = AdminPasswordSetup.randomPassword(random);
            assertThat(password.replace("-", "")).hasSize(24).doesNotContainPattern("[01ilo]");
            assertThat(seen.add(password)).isTrue();
        }
    }

    private void givenAdmin(String hash, UserStatus status) {
        admin.setPasswordHash(hash);
        admin.setStatus(status.name());
    }

    private void start(String configured) {
        setup(configured).afterSingletonsInstantiated();
    }

    private AdminPasswordSetup setup(String configured) {
        return new AdminPasswordSetup(
                configured, dataDirectory.toString(), users, secrets, encoder, transactionManager);
    }

    private Path passwordFile() {
        return dataDirectory.resolve("admin.password").toAbsolutePath();
    }

    private String passwordInFile() throws IOException {
        return Files.readString(passwordFile()).strip();
    }

    private static void assumePosix() {
        assumeTrue(java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    }
}
