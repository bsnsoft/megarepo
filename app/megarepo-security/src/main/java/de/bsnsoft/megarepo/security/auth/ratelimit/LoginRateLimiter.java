package de.bsnsoft.megarepo.security.auth.ratelimit;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.net.InetAddresses;
import de.bsnsoft.megarepo.core.network.IpNetwork;
import de.bsnsoft.megarepo.security.auth.AccountNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Slows down whoever guesses passwords, on every way MegaRepo takes one: the login page, HTTP
 * Basic and the token endpoint for Docker all end in the same authentication provider, and that
 * asks here first.
 *
 * <p>What is counted are <b>different wrong passwords</b>, for an account from an address,
 * within {@value #WINDOW_MINUTES} minutes:
 * <ul>
 *   <li>After {@value #LIMIT} the next one is not checked but answered with 429.
 *   <li>After {@value #LIMIT_UNDER_ATTACK}, if the address tries many accounts, or if the
 *       account is tried from many addresses.
 * </ul>
 *
 * <p>That a password is wrong is only known after it was checked, so an attempt counts from its
 * start and is taken back when it succeeds. Two consequences matter for builds:
 * <ul>
 *   <li>Hundreds of logins at the same time with the same right password are one password.
 *   <li>A job that still uses the old password after it was changed is one wrong password, no
 *       matter how often it runs. It does not lock out the jobs beside it.
 * </ul>
 *
 * <p><b>Nobody can lock an account.</b> The limit is for the account <em>from that address</em>,
 * so other addresses are not affected. And it does not apply to an address the account has
 * logged in from before, see {@link KnownLogins}: a guess from behind the same company gateway
 * as the build server must not stop the builds. The price is that such a guess is not slowed
 * down, except by the time it takes to check a password.
 *
 * <p>The counts are kept in memory, for this instance.
 */
@Component
public class LoginRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimiter.class);

    static final int LIMIT = 10;
    static final int LIMIT_UNDER_ATTACK = 3;
    /** Failing accounts of one address, or failing addresses of one account. */
    static final int MANY = 10;
    static final int WINDOW_MINUTES = 15;

    private static final String UNKNOWN_ADDRESS = "unknown";
    private static final int IPV6_NETWORK = 64;

    /**
     * @param account the same for all spellings under which a directory may find an account.
     *     Otherwise every space behind the name would be good for another ten guesses
     * @param address {@code null} for an account that is logged in and confirms its own password
     */
    private record Origin(String account, String address) {}

    /** Different values seen within one window. Guarded by its own monitor. */
    private static final class Window {
        private final long start;
        private final Set<Object> seen = new HashSet<>();
        private boolean reported;

        private Window(long start) {
            this.start = start;
        }
    }

    private final KnownLogins knownLogins;
    private final LongSupplier clock;
    private final SecretKeySpec key;

    private final Cache<Origin, Window> passwords = cache();
    private final Cache<String, Window> accountsByAddress = cache();
    private final Cache<String, Window> addressesByAccount = cache();

    private final ThreadLocal<String> clientAddress = new ThreadLocal<>();

    @Autowired
    public LoginRateLimiter(KnownLogins knownLogins) {
        this(knownLogins, System::nanoTime);
    }

    /** Test seam: lets tests step over the window without sleeping. */
    LoginRateLimiter(KnownLogins knownLogins, LongSupplier clock) {
        this.knownLogins = knownLogins;
        this.clock = clock;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.key = new SecretKeySpec(random, "HmacSHA256");
    }

    /** A password about to be checked. Say how it went, or it counts as wrong. */
    public interface Attempt {

        /** @param userId the account as it is stored */
        void succeeded(String userId);

        /** It could not be checked, for a reason that has nothing to do with it. */
        void undecided();
    }

    /** The current request comes from this address, until {@link #leave()}. */
    void enter(String address) {
        clientAddress.set(address);
    }

    void leave() {
        clientAddress.remove();
    }

    /**
     * To be called before a password is checked.
     *
     * @param account as the client sent it, whether it exists or not
     * @throws TooManyLoginAttemptsException if it must not be checked
     */
    public Attempt attempt(String account, String password) {
        String address = normalized(clientAddress.get());
        Origin origin = new Origin(AccountNames.comparable(account), address);
        long fingerprint = fingerprint(origin.account(), password);

        int limit = limitFor(origin);
        if (!admit(origin, fingerprint, limit)) {
            // Behind an address the account is known at, it is checked without being counted.
            boolean known = knownLogins.isKnown(account, address);
            report(account, origin, limit, known);
            if (!known) {
                throw new TooManyLoginAttemptsException(secondsLeft(origin));
            }
        }
        add(accountsByAddress, address, origin.account());
        add(addressesByAccount, origin.account(), address);
        return new Attempt() {
            @Override
            public void succeeded(String userId) {
                undecided();
                knownLogins.remember(userId, address);
            }

            @Override
            public void undecided() {
                if (takeBack(origin, fingerprint)) {
                    remove(accountsByAddress, address, origin.account());
                    remove(addressesByAccount, origin.account(), address);
                }
            }
        };
    }

    /**
     * The same for an account that is logged in and is asked for its password once more. Whoever
     * has taken over a session is at an address the account is known at, so that does not help here.
     */
    public Attempt confirmation(String account, String password) {
        Origin origin = new Origin(AccountNames.comparable(account), null);
        long fingerprint = fingerprint(origin.account(), password);
        if (!admit(origin, fingerprint, LIMIT)) {
            report(account, origin, LIMIT, false);
            throw new TooManyLoginAttemptsException(secondsLeft(origin));
        }
        return new Attempt() {
            @Override
            public void succeeded(String userId) {
                undecided();
            }

            @Override
            public void undecided() {
                takeBack(origin, fingerprint);
            }
        };
    }

    private int limitFor(Origin origin) {
        boolean attack = count(accountsByAddress, origin.address()) >= MANY
                || count(addressesByAccount, origin.account()) >= MANY;
        return attack ? LIMIT_UNDER_ATTACK : LIMIT;
    }

    /** Counts the password unless it is counted already. */
    private boolean admit(Origin origin, long fingerprint, int limit) {
        Window window = window(passwords, origin);
        synchronized (window) {
            if (window.seen.contains(fingerprint)) {
                return true;
            }
            if (window.seen.size() >= limit) {
                return false;
            }
            window.seen.add(fingerprint);
            return true;
        }
    }

    /** Once per window. Somebody who guesses must not be able to fill the log. */
    private void report(String account, Origin origin, int limit, boolean known) {
        Window window = window(passwords, origin);
        synchronized (window) {
            if (window.reported) {
                return;
            }
            window.reported = true;
        }
        log.warn("{} different wrong passwords for '{}' from {} within {} minutes. {}",
                limit, printable(account),
                origin.address() == null ? "somebody who is logged in with this account" : origin.address(),
                WINDOW_MINUTES,
                known ? "The account has logged in from there before, so further ones are still checked."
                        : "Further ones are refused until then.");
    }

    /** @return whether no other password is counted for this account from this address */
    private boolean takeBack(Origin origin, long fingerprint) {
        Window window = window(passwords, origin);
        synchronized (window) {
            window.seen.remove(fingerprint);
            return window.seen.isEmpty();
        }
    }

    // ---- Windows ----

    private static <K> Cache<K, Window> cache() {
        // Longer than a window, so that this only cleans up. The number bounds the memory.
        return CacheBuilder.newBuilder()
                .maximumSize(100_000)
                .expireAfterWrite(Duration.ofMinutes(2 * WINDOW_MINUTES))
                .build();
    }

    private <K> Window window(Cache<K, Window> windows, K key) {
        long now = clock.getAsLong();
        return windows.asMap().compute(key, (k, existing) ->
                existing == null || now - existing.start >= Duration.ofMinutes(WINDOW_MINUTES).toNanos()
                        ? new Window(now)
                        : existing);
    }

    private <K> void add(Cache<K, Window> windows, K key, Object value) {
        Window window = window(windows, key);
        synchronized (window) {
            if (window.seen.size() < MANY) {
                window.seen.add(value);
            }
        }
    }

    private <K> void remove(Cache<K, Window> windows, K key, Object value) {
        Window window = window(windows, key);
        synchronized (window) {
            window.seen.remove(value);
        }
    }

    private <K> int count(Cache<K, Window> windows, K key) {
        Window window = window(windows, key);
        synchronized (window) {
            return window.seen.size();
        }
    }

    private long secondsLeft(Origin origin) {
        long left = Duration.ofMinutes(WINDOW_MINUTES).toNanos() - (clock.getAsLong() - window(passwords, origin).start);
        return Math.max(1, Duration.ofNanos(left).toSeconds());
    }

    // ---- What is remembered ----

    /** Not the password: a number that means nothing outside of this process. */
    private long fingerprint(String account, String password) {
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            mac.update(account.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return ByteBuffer.wrap(mac.doFinal(password.getBytes(StandardCharsets.UTF_8))).getLong();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An IPv6 client can take any address of its network, so the network counts. */
    private static String normalized(String address) {
        if (address == null || !InetAddresses.isInetAddress(address)) {
            return UNKNOWN_ADDRESS;
        }
        var parsed = InetAddresses.forString(address);
        return IpNetwork.around(parsed, parsed.getAddress().length == 4 ? 32 : IPV6_NETWORK).toString();
    }

    /** The name comes from the client and ends up in the log. */
    private static String printable(String account) {
        String shortened = account.length() > 100 ? account.substring(0, 100) + "…" : account;
        return shortened.replaceAll("\\p{Cntrl}", "?");
    }
}
