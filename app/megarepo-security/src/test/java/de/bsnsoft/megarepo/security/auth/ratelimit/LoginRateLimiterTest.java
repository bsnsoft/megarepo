package de.bsnsoft.megarepo.security.auth.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoginRateLimiterTest {

    private static final String RIGHT = "the right password";
    private static final String BUILD_SERVER = "10.0.0.5";
    private static final String STRANGER = "10.0.0.66";

    private final AtomicLong now = new AtomicLong(1);
    private final Set<String> known = ConcurrentHashMap.newKeySet();
    private final AtomicInteger checked = new AtomicInteger();
    private LoginRateLimiter limiter;

    @BeforeEach
    void createLimiter() {
        limiter = new LoginRateLimiter(new KnownLogins(null) {
            @Override
            void remember(String userId, String address) {
                known.add(userId.toLowerCase(Locale.ROOT) + "@" + address);
            }

            @Override
            boolean isKnown(String account, String address) {
                return known.contains(account.toLowerCase(Locale.ROOT) + "@" + address);
            }
        }, now::get);
    }

    /** What the authentication provider does. @return whether the password was right */
    private boolean login(String address, String account, String password) {
        limiter.enter(address);
        try {
            LoginRateLimiter.Attempt attempt = limiter.attempt(account, password);
            checked.incrementAndGet();
            if (password.equals(RIGHT)) {
                attempt.succeeded(account);
                return true;
            }
            return false;
        } finally {
            limiter.leave();
        }
    }

    private void guess(String address, String account, int times) {
        for (int i = 0; i < times; i++) {
            assertThat(login(address, account, "guess " + i)).isFalse();
        }
    }

    @Test
    @DisplayName("another spelling of the name is not good for more guesses")
    void spellings() {
        String[] spellings = {"jdoe", "JDoe", " jdoe", "jdoe ", "j\u00addoe", "jd\u00f6e"};
        for (int i = 0; i < 10; i++) {
            login(STRANGER, spellings[i % spellings.length], "guess " + i);
        }

        for (String spelling : spellings) {
            assertThatThrownBy(() -> login(STRANGER, spelling, RIGHT)).isInstanceOf(TooManyLoginAttemptsException.class);
        }
        assertThat(checked).hasValue(10);
    }

    @Test
    @DisplayName("after ten different wrong passwords, the next is not checked, right or wrong")
    void limit() {
        guess(STRANGER, "admin", 10);

        assertThatThrownBy(() -> login(STRANGER, "admin", "guess 10"))
                .isInstanceOfSatisfying(TooManyLoginAttemptsException.class,
                        refusal -> assertThat(refusal.retryAfterSeconds()).isEqualTo(15 * 60));
        assertThatThrownBy(() -> login(STRANGER, "admin", RIGHT)).isInstanceOf(TooManyLoginAttemptsException.class);
        // Case does not make another account: for a directory it is the same.
        assertThatThrownBy(() -> login(STRANGER, "Admin", "guess 11")).isInstanceOf(TooManyLoginAttemptsException.class);
        assertThat(checked).hasValue(10);
    }

    @Test
    @DisplayName("the limit ends after 15 minutes, also if the guessing goes on")
    void window() {
        guess(STRANGER, "admin", 10);
        now.addAndGet(Duration.ofMinutes(14).toNanos());
        assertThatThrownBy(() -> login(STRANGER, "admin", RIGHT))
                .isInstanceOfSatisfying(TooManyLoginAttemptsException.class,
                        refusal -> assertThat(refusal.retryAfterSeconds()).isEqualTo(60));

        now.addAndGet(Duration.ofMinutes(1).toNanos());
        assertThat(login(STRANGER, "admin", RIGHT)).isTrue();
    }

    @Test
    @DisplayName("a stranger does not lock the account for others")
    void accountStaysOpen() {
        guess(STRANGER, "admin", 10);

        assertThat(login("10.0.0.7", "admin", RIGHT)).isTrue();
    }

    @Test
    @DisplayName("from an address the account has logged in from, right passwords always work")
    void knownAddress() {
        assertThat(login(BUILD_SERVER, "ci", RIGHT)).isTrue();
        guess(BUILD_SERVER, "ci", 50);

        assertThat(login(BUILD_SERVER, "ci", RIGHT)).isTrue();
        // That says nothing about other accounts there.
        guess(BUILD_SERVER, "admin", 10);
        assertThatThrownBy(() -> login(BUILD_SERVER, "admin", RIGHT)).isInstanceOf(TooManyLoginAttemptsException.class);
    }

    @Test
    @DisplayName("a job with an old password is one wrong password, however often it runs")
    void staleJob() {
        for (int i = 0; i < 1000; i++) {
            assertThat(login(BUILD_SERVER, "ci", "the old password")).isFalse();
        }
        assertThat(login(BUILD_SERVER, "ci", RIGHT)).isTrue();
        assertThat(login(BUILD_SERVER, "other-ci", RIGHT)).isTrue();
    }

    @Test
    @Timeout(30)
    @DisplayName("200 right logins at the same time pass, next to somebody who guesses")
    void manyAtOnce() throws Exception {
        var refused = new AtomicInteger();
        var passed = new AtomicInteger();
        var start = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 200; i++) {
                String account = "ci-" + i % 20;
                threads.submit(() -> {
                    limiter.enter(BUILD_SERVER);
                    start.await();
                    try {
                        LoginRateLimiter.Attempt attempt = limiter.attempt(account, RIGHT);
                        Thread.sleep(20); // the password is being checked
                        attempt.succeeded(account);
                        passed.incrementAndGet();
                    } catch (TooManyLoginAttemptsException e) {
                        refused.incrementAndGet();
                    }
                    return null;
                });
            }
            threads.submit(() -> {
                start.await();
                for (int i = 0; i < 1000; i++) {
                    try {
                        login(BUILD_SERVER, "admin", "guess " + i);
                    } catch (TooManyLoginAttemptsException e) {
                        // Meant for this one.
                    }
                }
                return null;
            });
            start.countDown();
        }
        assertThat(refused).hasValue(0);
        assertThat(passed).hasValue(200);
        assertThat(checked).hasValueLessThanOrEqualTo(10);
    }

    @Test
    @Timeout(30)
    @DisplayName("guesses at the same time are not checked beyond the limit either")
    void parallelGuesses() {
        var admitted = new AtomicInteger();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 500; i++) {
                String password = "guess " + i;
                threads.submit(() -> {
                    limiter.enter(STRANGER);
                    try {
                        limiter.attempt("admin", password);
                        admitted.incrementAndGet();
                    } catch (TooManyLoginAttemptsException e) {
                        // One of 490.
                    }
                });
            }
        }
        assertThat(admitted).hasValue(10);
    }

    @Test
    @DisplayName("an address that tries many accounts gets fewer attempts for each")
    void spraying() {
        for (int account = 0; account < 10; account++) {
            guess(STRANGER, "user" + account, 1);
        }
        guess(STRANGER, "admin", 3);

        assertThatThrownBy(() -> login(STRANGER, "admin", "guess 3")).isInstanceOf(TooManyLoginAttemptsException.class);
        // A right password at the first try is no guess.
        assertThat(login(STRANGER, "jdoe", RIGHT)).isTrue();
        assertThat(login("10.0.0.7", "admin", RIGHT)).isTrue();
    }

    @Test
    @DisplayName("an account that is tried from many addresses gets fewer attempts from each")
    void distributed() {
        for (int i = 0; i < 10; i++) {
            guess("10.1.0." + i, "admin", 1);
        }
        guess("10.1.0.99", "admin", 3);

        assertThatThrownBy(() -> login("10.1.0.99", "admin", "guess 3")).isInstanceOf(TooManyLoginAttemptsException.class);
        assertThat(login("10.2.0.1", "admin", RIGHT)).isTrue();
    }

    @Test
    @DisplayName("right logins of many accounts from one address are no attack")
    void manyRightLogins() {
        for (int i = 0; i < 50; i++) {
            assertThat(login(BUILD_SERVER, "user" + i, RIGHT)).isTrue();
        }
        guess(BUILD_SERVER, "admin", 10);
    }

    @Test
    @DisplayName("an IPv6 client does not get around the limit within its own network")
    void ipv6() {
        for (int i = 0; i < 10; i++) {
            login("2001:db8:1:2::" + i, "admin", "guess " + i);
        }
        assertThatThrownBy(() -> login("2001:db8:1:2:ffff::1", "admin", RIGHT))
                .isInstanceOf(TooManyLoginAttemptsException.class);
        assertThat(login("2001:db8:1:3::1", "admin", RIGHT)).isTrue();
    }

    @Test
    @DisplayName("confirming the own password is limited everywhere, and apart from logging in")
    void confirmation() {
        login(BUILD_SERVER, "ci", RIGHT);
        for (int i = 0; i < 10; i++) {
            limiter.confirmation("ci", "guess " + i);
        }
        assertThatThrownBy(() -> limiter.confirmation("ci", RIGHT)).isInstanceOf(TooManyLoginAttemptsException.class);
        assertThat(login("10.0.0.8", "ci", RIGHT)).isTrue();
    }

    @Test
    @DisplayName("without an address, everybody is one client")
    void noAddress() {
        var seen = new HashSet<Boolean>();
        for (int i = 0; i < 10; i++) {
            seen.add(login(i % 2 == 0 ? null : "not an address", "admin", "guess " + i));
        }
        assertThat(seen).containsExactly(false);
        assertThatThrownBy(() -> login(null, "admin", RIGHT)).isInstanceOf(TooManyLoginAttemptsException.class);
    }
}
