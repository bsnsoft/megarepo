package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.security.auth.VerifiedPasswords.Login;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.AccessFixture;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What saves the check of a password, and what must not. */
class VerifiedPasswordsTest {

    private static final String RIGHT = "right";
    private static final Duration INTERVAL = Duration.ofSeconds(60);

    private final AccessFixture tables = new AccessFixture();
    private final AccessData accessData = tables.accessData();
    private final AtomicInteger checks = new AtomicInteger();
    private long nanos;
    private VerifiedPasswords passwords = passwords(INTERVAL);
    private UserEntity alice;

    /** The accounts that the directory says belong to the same person. */
    private Set<String> samePerson = Set.of("jdoe");

    /** Where the passwords of accounts from a directory are. */
    private String inDirectory = RIGHT;

    @BeforeEach
    void anAccount() {
        alice = tables.user("alice", "nx-publisher");
        alice.setPasswordHash("hash of " + RIGHT);
    }

    private VerifiedPasswords passwords(Duration interval) {
        return new VerifiedPasswords(accessData, interval, () -> nanos);
    }

    private void pass(Duration time) {
        nanos += time.toNanos();
        tables.pass(time);
    }

    private void changedHere() {
        accessData.forget(new AccessChangedEvent());
    }

    /** Stands for bcrypt, or for the directory, and always looks at the database. */
    private Login check(String userId, String password) {
        checks.incrementAndGet();
        UserEntity user = tables.userRepository.findById(userId).orElseThrow();
        Account account = Account.of(user);
        String expected = account.fromDirectory() ? inDirectory : account.passwordHash().replace("hash of ", "");
        if (!user.getStatus().equals("ACTIVE") || !password.equals(expected)) {
            throw new BadCredentialsException("Invalid credentials");
        }
        return new Login(account, account.fromDirectory() ? new DirectoryCheck(UUID.randomUUID(), Instant.now(), samePerson) : null);
    }

    private Account login(String password) {
        return passwords.findOrCheck("alice", password, () -> check("alice", password)).account();
    }

    private int checksOf(Runnable logins) {
        int before = checks.get();
        logins.run();
        return checks.get() - before;
    }

    @Test
    @DisplayName("a right password is checked once, and once more every five minutes")
    void rightPassword() {
        for (int i = 0; i < 100; i++) {
            assertThat(login(RIGHT).roles()).containsExactly("nx-publisher");
        }
        assertThat(checks).hasValue(1);

        pass(Duration.ofMinutes(5));
        login(RIGHT);
        assertThat(checks).hasValue(2);
    }

    @Test
    @DisplayName("a wrong password is checked every time, whether the right one is remembered or not")
    void wrongPassword() {
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> login("wrong")).isInstanceOf(BadCredentialsException.class);
        }
        login(RIGHT);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> login("wrong")).isInstanceOf(BadCredentialsException.class);
        }
        assertThat(checks).hasValue(7);
        assertThat(checksOf(() -> login(RIGHT))).as("which does not forget the right one").isZero();
    }

    @Test
    @DisplayName("a change on this instance counts at once")
    void changedOnThisInstance() {
        login(RIGHT);
        alice.setRoles(Set.of("nx-viewer"));
        changedHere();
        assertThat(checksOf(() -> assertThat(login(RIGHT).roles()).containsExactly("nx-viewer"))).isZero();

        alice.setPasswordHash("hash of new");
        changedHere();
        assertThatThrownBy(() -> login(RIGHT)).isInstanceOf(BadCredentialsException.class);
        login("new");

        alice.setStatus("LOCKED");
        changedHere();
        assertThatThrownBy(() -> login("new")).isInstanceOf(BadCredentialsException.class);
        alice.setStatus("ACTIVE");
        alice.invalidateTokens();
        changedHere();
        assertThat(checksOf(() -> login("new"))).as("unlocked, with another stamp").isEqualTo(1);

        tables.deleteUser("alice");
        changedHere();
        assertThatThrownBy(() -> login("new")).isNotNull();
    }

    @Test
    @DisplayName("a change on another instance counts within half a minute")
    void changedElsewhere() {
        login(RIGHT);
        alice.setPasswordHash("hash of new");
        alice.setRoles(Set.of("nx-viewer"));

        pass(Duration.ofSeconds(31));
        assertThatThrownBy(() -> login(RIGHT)).isInstanceOf(BadCredentialsException.class);
        assertThat(login("new").roles()).containsExactly("nx-viewer");
    }

    @Test
    @DisplayName("a new password from another instance is remembered at once, not only when the old data is gone")
    void newPasswordFromElsewhere() {
        login(RIGHT);
        alice.setPasswordHash("hash of new");
        assertThat(checksOf(() -> {
            login("new");
            login("new");
        })).isEqualTo(1);
    }

    @Test
    @DisplayName("the directory is asked again after the configured time, or every time")
    void directory() {
        alice.setSource("ldap");
        assertThat(checksOf(() -> {
            login(RIGHT);
            login(RIGHT);
        })).isEqualTo(1);
        inDirectory = "changed there";
        pass(INTERVAL.minusSeconds(1));
        assertThat(checksOf(() -> login(RIGHT))).isZero();
        pass(Duration.ofSeconds(1));
        assertThatThrownBy(() -> login(RIGHT)).isInstanceOf(BadCredentialsException.class);

        passwords = passwords(Duration.ZERO);
        assertThat(checksOf(() -> {
            login("changed there");
            login("changed there");
        })).isEqualTo(2);
        alice.setSource("default");
        changedHere();
        assertThat(checksOf(() -> {
            login(RIGHT);
            login(RIGHT);
        })).as("which is only about the directory").isEqualTo(1);
    }

    // ---- A directory finds an account under other spellings, too ----

    private Account loginAs(String name) {
        return passwords.findOrCheck(name, RIGHT, () -> check("jdoe", RIGHT)).account();
    }

    @Test
    @DisplayName("each spelling of a name is remembered, for the account it leads to")
    void otherSpellings() {
        tables.user("jdoe", "nx-viewer").setSource("ldap");
        assertThat(checksOf(() -> {
            for (int i = 0; i < 10; i++) {
                assertThat(loginAs("jdoe").userId()).isEqualTo("jdoe");
                assertThat(loginAs("JDoe").userId()).isEqualTo("jdoe");
            }
        })).isEqualTo(2);

        tables.user("JDoe", "nx-viewer").setPasswordHash("hash of another");
        changedHere();
        assertThatThrownBy(() -> passwords.findOrCheck("JDoe", RIGHT, () -> check("JDoe", RIGHT)))
                .as("a local account of this name has been created").isInstanceOf(BadCredentialsException.class);
    }

    @Test
    @DisplayName("what is remembered ends when another account of the same person is locked")
    void anotherAccountIsLocked() {
        UserEntity other = tables.user("jane", "nx-viewer");
        other.setSource("ldap");
        tables.user("jdoe", "nx-viewer").setSource("ldap");
        samePerson = Set.of("jdoe", "jane");
        loginAs("jdoe");

        other.setStatus("LOCKED");
        pass(Duration.ofSeconds(31));
        assertThat(checksOf(() -> loginAs("jdoe"))).as("noticed after half a minute").isEqualTo(1);
        other.setStatus("ACTIVE");
        changedHere();
        loginAs("jdoe");
        other.setStatus("DISABLED");
        changedHere();
        assertThat(checksOf(() -> loginAs("jdoe"))).as("noticed at once").isEqualTo(1);
    }

    /** All of them wait until the first check runs, and that does not end before they do. */
    private List<Object> atOnce(int number, String password, Runnable duringTheCheck) throws Exception {
        var running = new CountDownLatch(1);
        var results = new ArrayList<Object>();
        try (var threads = Executors.newFixedThreadPool(number)) {
            var logins = new ArrayList<Future<Account>>();
            for (int i = 0; i < number; i++) {
                logins.add(threads.submit(() -> passwords.findOrCheck("alice", password, () -> {
                    if (checks.get() > 0) {
                        return check("alice", password);
                    }
                    try {
                        Login login = check("alice", password);
                        running.countDown();
                        Thread.sleep(300);
                        duringTheCheck.run();
                        return login;
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    } catch (BadCredentialsException e) {
                        sleep();
                        throw e;
                    }
                }).account()));
            }
            running.await(5, TimeUnit.SECONDS);
            for (Future<Account> login : logins) {
                try {
                    results.add(login.get(10, TimeUnit.SECONDS));
                } catch (java.util.concurrent.ExecutionException e) {
                    results.add(e.getCause());
                }
            }
        }
        return results;
    }

    private static void sleep() {
        try {
            Thread.sleep(300);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("a hundred first requests with the same password cost one check")
    void firstRequestsOfABuild() throws Exception {
        assertThat(atOnce(100, RIGHT, () -> {})).hasSize(100).allMatch(Account.class::isInstance);
        assertThat(checks).hasValue(1);
    }

    @Test
    @DisplayName("a wrong password that is sent many times at once is refused for all of them")
    void wrongPasswordAtOnce() throws Exception {
        List<Object> results = atOnce(20, "wrong", () -> {});
        assertThat(results).hasSize(20).allMatch(BadCredentialsException.class::isInstance);
        assertThat(results).as("Spring Security notes the request in it").doesNotHaveDuplicates();
        assertThat(checks).hasValue(1);
    }

    @Test
    @DisplayName("who waits for a check does not get in with a password that was changed meanwhile")
    void changedDuringTheCheck() throws Exception {
        List<Object> results = atOnce(20, RIGHT, () -> {
            alice.setPasswordHash("hash of new");
            changedHere();
        });
        assertThat(results.stream().filter(Account.class::isInstance)).as("the one that had begun").hasSize(1);
        assertThat(results.stream().filter(BadCredentialsException.class::isInstance)).hasSize(19);
    }

    @Test
    @DisplayName("a check that fails for another reason does not leave anybody waiting")
    void failure() {
        assertThatThrownBy(() -> passwords.findOrCheck("alice", RIGHT, () -> {
            throw new StackOverflowError();
        })).isInstanceOf(StackOverflowError.class);
        assertThatThrownBy(() -> passwords.findOrCheck("alice", RIGHT, () -> {
            throw new IllegalStateException("no connection");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(login(RIGHT)).isNotNull();
    }

    @Test
    @DisplayName("the stored hash does not get into the log")
    void hash() {
        assertThat(new Login(Account.of(alice), null).toString()).contains("alice").doesNotContain("hash of");
    }
}
