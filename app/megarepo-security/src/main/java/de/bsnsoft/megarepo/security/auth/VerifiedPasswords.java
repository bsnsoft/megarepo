package de.bsnsoft.megarepo.security.auth;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Remembers for a short time that a password was right.
 *
 * <p>Build tools send name and password with every request: pip 21 from the first one on, Maven 3.9
 * as soon as one has been refused without (recorded). Checking a password is slow on purpose
 * (bcrypt), or a question to the directory, so a build spent nearly all of its time there.
 *
 * <p><b>What is kept</b> is neither the password nor anything that could be used in its place: an
 * HMAC with a random key that only this process has and never writes down. It covers the stored
 * hash and the token stamp of the account as well, and it is compared with those the account has
 * <em>now</em> ({@link AccessData}). So nothing has to be deleted here when something changes: a
 * new password, a locked account and a role that is taken away count at once on the instance
 * where it happens, and within {@code AccessData.MAX_AGE} on others, as they do for tokens.
 *
 * <p>A directory does not tell when a password is changed there. How long it is not asked again is
 * up to {@code megarepo.security.ldap.password-check-interval}.
 *
 * <p>Only right passwords are remembered. A wrong one is checked and counted every time, see
 * {@code LoginRateLimiter}, which has to be asked before this is: an address that may not guess any
 * more must not find out here either.
 */
@Component
public class VerifiedPasswords {

    /** For accounts of MegaRepo. Not longer, so that little is left in memory of who is not active. */
    private static final Duration LOCAL = Duration.ofMinutes(5);

    private static final int MAX_ACCOUNTS = 10_000;

    /** @param directory {@code null} for an account of MegaRepo */
    private record Verified(String userId, byte[] proof, long since, DirectoryCheck directory) {}

    /** @param directory what the directory said when it was asked, {@code null} if there is none */
    public record Login(Account account, DirectoryCheck directory) {}

    private final AccessData accessData;
    private final Duration directoryInterval;
    private final LongSupplier clock;
    private final SecretKeySpec key;
    /** By the name that was typed. A directory finds an account under other spellings of its name, too. */
    private final Cache<String, Verified> byName;
    /** By name and password, as an HMAC like the rest. */
    private final Map<ByteBuffer, CompletableFuture<Void>> runningChecks = new ConcurrentHashMap<>();

    @Autowired
    public VerifiedPasswords(
            AccessData accessData,
            @Value("${megarepo.security.ldap.password-check-interval}") Duration directoryInterval) {
        this(accessData, directoryInterval, System::nanoTime);
    }

    /** Test seam: lets tests pass the time without sleeping. */
    public VerifiedPasswords(AccessData accessData, Duration directoryInterval, LongSupplier clock) {
        this.accessData = accessData;
        this.directoryInterval = directoryInterval;
        this.clock = clock;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.key = new SecretKeySpec(random, "HmacSHA256");
        // This only cleans up. How long an entry counts is decided when it is used.
        this.byName = CacheBuilder.newBuilder()
                .maximumSize(MAX_ACCOUNTS)
                .expireAfterWrite(LOCAL.compareTo(directoryInterval) > 0 ? LOCAL : directoryInterval)
                .build();
    }

    /**
     * The account this password is right for, checked only if that has not just been done.
     *
     * <p>A build starts with many requests at once. If they bring the same password, one of them
     * has it checked and the others wait for that.
     *
     * @param name as it was typed
     * @param check says for which account the password is right, or throws
     */
    public Login findOrCheck(String name, String password, Supplier<Login> check) {
        Optional<Login> known = find(name, password);
        if (known.isPresent()) {
            return known.get();
        }
        ByteBuffer attempt = ByteBuffer.wrap(hmac(name, password));
        var mine = new CompletableFuture<Void>();
        CompletableFuture<Void> running = runningChecks.putIfAbsent(attempt, mine);
        if (running != null) {
            await(running);
            // Not simply its result: the password may have been changed since that check began. And
            // if it is not to be remembered, everybody has to ask.
            return find(name, password).orElseGet(() -> checkNow(name, password, check));
        }
        try {
            // Another check may have ended between the first look and now.
            Login login = find(name, password).orElseGet(() -> checkNow(name, password, check));
            mine.complete(null);
            return login;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            runningChecks.remove(attempt);
            mine.cancel(false); // Only if it ended with an Error. Nobody may wait for ever.
        }
    }

    /** A wrong password is wrong for all who bring it at this moment. */
    private static void await(CompletableFuture<Void> check) {
        try {
            check.join();
        } catch (CancellationException e) {
            throw new IllegalStateException("The check of the password was aborted", e);
        } catch (CompletionException e) {
            if (e.getCause() instanceof AuthenticationException refusal) {
                // Not the same object: Spring Security notes in it which request it belongs to.
                throw new BadCredentialsException(refusal.getMessage(), refusal);
            }
            throw e.getCause() instanceof RuntimeException failure ? failure : e;
        }
    }

    private Login checkNow(String name, String password, Supplier<Login> check) {
        Login login = check.get();
        remember(name, login, password);
        return login;
    }

    private Optional<Login> find(String name, String password) {
        Verified verified = byName.getIfPresent(name);
        if (verified == null || clock.getAsLong() - verified.since() >= lifetime(verified.directory()).toNanos()) {
            return Optional.empty();
        }
        // An account of exactly this name goes before one that the directory has found by it.
        if (!name.equals(verified.userId()) && accessData.isAccount(name)) {
            return Optional.empty();
        }
        return accessData.account(verified.userId())
                .filter(account -> MessageDigest.isEqual(verified.proof(), proof(account, password)))
                .filter(account -> verified.directory() == null
                        || !accessData.isLockedUnderAnotherName(account, verified.directory().accounts()))
                .map(account -> new Login(account, verified.directory()));
    }

    /** With the account as it was when it was checked. If it has changed since, this has no effect. */
    private void remember(String name, Login login, String password) {
        if (!lifetime(login.directory()).isPositive()) {
            return;
        }
        String userId = login.account().userId();
        byName.put(name,
                new Verified(userId, proof(login.account(), password), clock.getAsLong(), login.directory()));
        // A change made on another instance may not have been noticed yet. Until it is, no
        // comparison would succeed, and every request would have the password checked again.
        accessData.currentAccount(userId);
    }

    private Duration lifetime(DirectoryCheck directory) {
        return directory == null ? LOCAL : directoryInterval;
    }

    private byte[] proof(Account account, String password) {
        return hmac(account.userId(), account.passwordHash(), account.tokenStamp(),
                String.valueOf(account.fromDirectory()), password);
    }

    /** Each value with its length, so that no two different lists look the same. */
    private byte[] hmac(String... values) {
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            for (String value : values) {
                byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
                mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(value == null ? -1 : bytes.length).array());
                mac.update(bytes);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
