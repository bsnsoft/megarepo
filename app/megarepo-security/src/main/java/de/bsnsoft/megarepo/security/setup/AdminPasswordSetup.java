package de.bsnsoft.megarepo.security.setup;

import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.InstanceSecretEntity;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.PublishedCredentials;
import de.bsnsoft.megarepo.security.service.PasswordChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Optional;

/**
 * Gives the built-in {@code admin} account a password nobody can look up in the
 * source, and deals with installations that still have the one that could be.
 *
 * <p>What happens on a start depends only on the password hash in the database:
 *
 * <ul>
 *   <li><b>Marker from V21</b> — a new installation, nobody has ever had a password.
 *       {@code megarepo.security.default-admin-password} is applied if it is set;
 *       otherwise a random password is generated and written to
 *       {@link InitialPasswordFile}.
 *   <li><b>The generated hash</b> — the password is still the one from that file.
 *       Setting the property now replaces it, which is the way back in if the file is
 *       gone, for instance with a container that had no volume.
 *   <li><b>A hash shipped by V2 or V3</b> — an existing installation nobody secured.
 *       The property is applied if it is set: the operator wrote it down for exactly
 *       this and earlier versions ignored it. Otherwise the login keeps working, or an
 *       update would lock the administrator out, but every start warns and the web UI
 *       insists on a new password.
 *   <li><b>Anything else</b> — somebody chose this password. It is never touched,
 *       whatever the property says.
 * </ul>
 *
 * <p>This runs once all beans exist and before the web server accepts connections
 * (the connector starts with the lifecycle beans, after this callback), so there is no
 * moment at which the server answers with an unfinished account. The row lock makes
 * instances that start at the same time take turns; the second one finds the password
 * the first one set.
 */
@Component
public class AdminPasswordSetup implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(AdminPasswordSetup.class);

    static final String ADMIN_USER = "admin";

    /** Set by {@code V21__retire_published_passwords.sql} on a new installation. Matches no password. */
    static final String PENDING_HASH = "!initial-password-pending";

    /** Name under which the hash of a generated password is remembered, to recognise it later. */
    static final String GENERATED_HASH_NAME = "initial-admin-password-hash";

    /** BCrypt uses 72 bytes of a password; the encoder refuses longer ones. */
    static final int MAX_PASSWORD_BYTES = 72;

    /** Lower case and digits without the ones that look alike: 0/o, 1/i/l. */
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";

    private static final int GROUPS = 6;
    private static final int GROUP_LENGTH = 4;

    private static final String PROPERTY = "megarepo.security.default-admin-password";

    private final String configuredPassword;
    private final UserJpaRepository users;
    private final InstanceSecretJpaRepository secrets;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transaction;
    private final InitialPasswordFile passwordFile;

    public AdminPasswordSetup(
            @Value("${" + PROPERTY + ":}") String configuredPassword,
            @Value("${megarepo.data-directory:./data}") String dataDirectory,
            UserJpaRepository users,
            InstanceSecretJpaRepository secrets,
            PasswordEncoder passwordEncoder,
            PlatformTransactionManager transactionManager) {
        this.configuredPassword = configuredPassword;
        this.users = users;
        this.secrets = secrets;
        this.passwordEncoder = passwordEncoder;
        this.transaction = new TransactionTemplate(transactionManager);
        this.passwordFile = new InitialPasswordFile(Path.of(dataDirectory));
    }

    @Override
    public void afterSingletonsInstantiated() {
        Optional<String> configured = usableConfiguredPassword();
        boolean fileIsStale = Boolean.TRUE.equals(transaction.execute(status -> setUp(configured)));
        // After the commit: a password file must not disappear for a change that is
        // rolled back.
        if (fileIsStale) {
            passwordFile.delete();
        }
    }

    /** The file has served its purpose as soon as the administrator has a password of their own. */
    @TransactionalEventListener(fallbackExecution = true)
    public void onPasswordChanged(PasswordChangedEvent event) {
        if (ADMIN_USER.equals(event.userId())) {
            passwordFile.delete();
        }
    }

    /** @return whether a password file left behind by an earlier start is out of date */
    private boolean setUp(Optional<String> configured) {
        // First, so that everything below sees what an instance that was faster has done.
        Optional<UserEntity> account = users.findForUpdate(ADMIN_USER);
        Optional<String> generatedHash =
                secrets.findById(GENERATED_HASH_NAME).map(InstanceSecretEntity::getValue);

        // No account, or one that LDAP has taken over: there is no local login to secure.
        UserEntity admin = account.filter(user -> !"ldap".equals(user.getSource())).orElse(null);
        if (admin == null) {
            return generatedHash.isPresent();
        }

        String hash = admin.getPasswordHash();
        boolean pending = PENDING_HASH.equals(hash);
        boolean generated = generatedHash.filter(hash::equals).isPresent();
        boolean published = PublishedCredentials.isPasswordHash(hash);

        if (pending || generated || published) {
            if (configured.isPresent()) {
                apply(admin, configured.get());
                return generatedHash.isPresent();
            }
            if (pending) {
                generate(admin);
            } else if (generated) {
                remindOfGeneratedPassword(hash);
            } else {
                requireChange(admin);
                warnAboutPublishedPassword();
            }
            return false;
        }

        if (PublishedCredentials.isHashOfPassword(hash, passwordEncoder)) {
            // Somebody deliberately set the old default again. Their choice stands, but
            // it is as public as the shipped hash.
            warnAboutPublishedPassword();
        }
        return generatedHash.isPresent();
    }

    private void apply(UserEntity admin, String password) {
        admin.setPasswordHash(passwordEncoder.encode(password));
        if (UserStatus.CHANGE_PASSWORD.name().equals(admin.getStatus())) {
            admin.setStatus(UserStatus.ACTIVE.name());
        }
        admin.setUpdatedAt(Instant.now());
        users.save(admin);
        log.info("The password of '{}' has been set from {}", ADMIN_USER, PROPERTY);
    }

    private void generate(UserEntity admin) {
        String password = randomPassword(new SecureRandom());
        String hash = passwordEncoder.encode(password);
        try {
            // Before the commit, while the row is locked: if this fails the account stays
            // pending and the next start tries again. The other way round, a full disk
            // would leave a password that nobody knows.
            passwordFile.write(password);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Cannot write the initial administrator password to %s (%s). Make the directory writable, or set %s."
                            .formatted(passwordFile.path(), e, PROPERTY), e);
        }
        secrets.insertIfAbsent(GENERATED_HASH_NAME, hash);
        admin.setPasswordHash(hash);
        admin.setStatus(UserStatus.CHANGE_PASSWORD.name());
        admin.setUpdatedAt(Instant.now());
        users.save(admin);
        logBanner(
                "A random initial password for '" + ADMIN_USER + "' has been written to",
                "  " + passwordFile.path(),
                "Log in to the web UI with it and choose your own. The file is deleted then.");
    }

    private void remindOfGeneratedPassword(String hash) {
        if (passwordFile.holdsPasswordOf(hash, passwordEncoder)) {
            log.warn("'{}' still has its generated initial password. It is in {}", ADMIN_USER, passwordFile.path());
        } else {
            log.warn("'{}' still has its generated initial password, which is not in {}. It is in the data directory of "
                    + "the instance that generated it. If that file is gone, set {} and restart.",
                    ADMIN_USER, passwordFile.path(), PROPERTY);
        }
    }

    /**
     * V2 seeds the status that makes the web UI ask for a new password, but it can be
     * edited back to ACTIVE without changing the password. A locked or disabled
     * account stays that way.
     */
    private void requireChange(UserEntity admin) {
        if (UserStatus.ACTIVE.name().equals(admin.getStatus())) {
            admin.setStatus(UserStatus.CHANGE_PASSWORD.name());
            admin.setUpdatedAt(Instant.now());
            users.save(admin);
        }
    }

    private static void warnAboutPublishedPassword() {
        logBanner(
                "SECURITY WARNING: '" + ADMIN_USER + "' still has the default password of earlier",
                "MegaRepo versions. It is public, so anyone who can reach this server can log",
                "in as administrator. Change it in the web UI now.");
    }

    private Optional<String> usableConfiguredPassword() {
        if (configuredPassword == null || configuredPassword.isBlank()) {
            return Optional.empty();
        }
        if (PublishedCredentials.isPassword(configuredPassword)) {
            log.warn("{} is set to the public default password of earlier versions and is ignored. Remove it, or set "
                    + "a password of your own.", PROPERTY);
            return Optional.empty();
        }
        if (configuredPassword.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            log.error("{} is longer than {} bytes, the limit for a password, and is ignored.",
                    PROPERTY, MAX_PASSWORD_BYTES);
            return Optional.empty();
        }
        return Optional.of(configuredPassword);
    }

    /** 24 random characters (about 119 bits) in groups of four, e.g. {@code k7mf-9wqx-...}. */
    static String randomPassword(SecureRandom random) {
        StringBuilder password = new StringBuilder();
        for (int i = 0; i < GROUPS * GROUP_LENGTH; i++) {
            if (i > 0 && i % GROUP_LENGTH == 0) {
                password.append('-');
            }
            password.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return password.toString();
    }

    private static void logBanner(String... lines) {
        String rule = "*".repeat(78);
        log.warn("\n{}\n* {}\n{}", rule, String.join("\n* ", lines), rule);
    }
}
