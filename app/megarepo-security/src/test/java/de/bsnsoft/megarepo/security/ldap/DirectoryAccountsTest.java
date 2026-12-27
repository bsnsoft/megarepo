package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.security.auth.AccountNames;
import de.bsnsoft.megarepo.security.auth.DirectoryCheck;
import de.bsnsoft.megarepo.security.auth.VerifiedPasswords;
import de.bsnsoft.megarepo.security.auth.ratelimit.KnownLogins;
import de.bsnsoft.megarepo.security.auth.ratelimit.LoginRateLimiter;
import de.bsnsoft.megarepo.security.ldap.DirectorySessions.Answer;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.AccessFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** One person in a directory, and the accounts that go by different spellings of their name. */
class DirectoryAccountsTest {

    private final AccessFixture tables = new AccessFixture();
    private final AccessData accessData = tables.accessData();
    private final TestDirectory directory = new TestDirectory();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final DirectoryRoles roles =
            new DirectoryRoles(tables.userRepository, mock(JdbcTemplate.class), event -> changed());
    private final DirectoryAccounts accounts = new DirectoryAccounts(
            directory, accessData, tables.userRepository, roles, encoder, TransactionOperations.withoutTransaction());
    private final DirectorySessions sessions = new DirectorySessions(directory, accounts, roles);
    private final LdapAwareAuthenticationProvider provider = new LdapAwareAuthenticationProvider(
            tables.userRepository, encoder, directory, accounts, new LoginRateLimiter(mock(KnownLogins.class)),
            new VerifiedPasswords(accessData, Duration.ZERO));

    private void changed() {
        accessData.forget(new AccessChangedEvent());
    }

    private UserEntity ldapAccount(String name, String status) {
        UserEntity account = tables.user(name, "role of " + name);
        account.setSource("ldap");
        account.setStatus(status);
        changed();
        return account;
    }

    private Authentication login(String name) {
        return provider.authenticate(new UsernamePasswordAuthenticationToken(name, TestDirectory.PASSWORD));
    }

    private void assertRefused(String name) {
        Set<String> before = tables.userIds();
        assertThatThrownBy(() -> login(name)).as(name).isInstanceOf(BadCredentialsException.class);
        assertThat(tables.userIds()).as("accounts after '%s'", name).isEqualTo(before);
    }

    // ---- One account ----

    @ParameterizedTest
    @ValueSource(strings = {"LOCKED", "DISABLED"})
    @DisplayName("a locked account stays locked, whatever spelling its owner finds")
    void lockedInEverySpelling(String status) {
        directory.ignoring = AccountNames::comparable;
        directory.add("Jörg Groß");
        ldapAccount("Jörg Groß", status);

        for (String spelling : List.of("Jörg Groß", "jörg groß", "JÖRG GROSS", " Jörg Groß", "Jörg  Groß ",
                "Jo\u0308rg Groß", "Jörg\u00a0Groß", "Jö\u00adrg Groß", "Jorg Gross")) {
            assertRefused(spelling);
        }
    }

    @Test
    @DisplayName("the directory finds an entry under a spelling nobody has thought of: what counts is the name it gives")
    void lockedInAnUnknownSpelling() {
        directory.ignoring = name -> name.replace("0", "o");
        directory.add("bob");
        ldapAccount("bob", "DISABLED");

        assertRefused("b0b");
    }

    @Test
    @DisplayName("a new account has the name from the directory, not the one that was typed")
    void newAccount() {
        directory.add("jdoe");

        assertThat(login(" JDoe").getName()).isEqualTo("jdoe");
        assertThat(login("jdoe").getName()).isEqualTo("jdoe");
        assertThat(tables.userIds()).containsExactly("jdoe");
    }

    @Test
    @DisplayName("the only account of a person is used, with its name and its roles")
    void existingAccount() {
        directory.add("jdoe");
        ldapAccount("JDoe", "ACTIVE");

        for (String spelling : List.of("jdoe", "JDoe", "JDOE ")) {
            Authentication login = login(spelling);
            assertThat(login.getName()).isEqualTo("JDoe");
            assertThat(login.getAuthorities()).extracting(Object::toString).contains("ROLE_role of JDoe");
        }
        assertThat(tables.userIds()).containsExactly("JDoe");
    }

    @Test
    @DisplayName("an account that another instance has just made is used, although nobody has been told")
    void createdElsewhere() {
        directory.add("jdoe");
        directory.add("other");
        login("other");
        login("other"); // Now the names of all accounts are in memory.
        tables.user("JDoe", "nx-viewer").setSource("ldap");

        assertThat(login("jdoe").getName()).isEqualTo("JDoe");
    }

    // ---- Several accounts ----

    @Test
    @DisplayName("who has several accounts keeps them, and another spelling leads to one of them")
    void severalAccounts() {
        directory.add("jdoe");
        ldapAccount("JDOE", "ACTIVE").setCreatedAt(Instant.EPOCH);
        ldapAccount("JDoe", "ACTIVE");
        changed();

        assertThat(login("JDoe").getName()).isEqualTo("JDoe");
        assertThat(login("JDOE").getName()).isEqualTo("JDOE");
        assertThat(login("jdoe").getName()).as("the older one").isEqualTo("JDOE");
        ldapAccount("jdoe", "ACTIVE");
        assertThat(login("jDoe").getName()).as("the one with the name in the directory").isEqualTo("jdoe");
        assertThat(tables.userIds()).hasSize(3);
        assertThat(((DirectoryCheck) login("JDoe").getDetails()).accounts())
                .containsExactlyInAnyOrder("jdoe", "JDoe", "JDOE");
    }

    @Test
    @DisplayName("if one of several accounts is locked, none can be used, and no session is renewed")
    void oneOfSeveralIsLocked() {
        directory.add("jdoe");
        UserEntity locked = ldapAccount("jdoe", "ACTIVE");
        ldapAccount("JDoe", "ACTIVE");
        assertThat(sessions.ask("JDoe", TestDirectory.SERVER)).isInstanceOfSatisfying(Answer.Confirmed.class,
                answer -> assertThat(answer.check().accounts()).containsExactlyInAnyOrder("jdoe", "JDoe"));

        locked.setStatus("DISABLED");
        changed();

        for (String spelling : List.of("jdoe", "JDoe", "JDOE")) {
            assertRefused(spelling);
        }
        assertThat(sessions.ask("JDoe", TestDirectory.SERVER)).isInstanceOf(Answer.Locked.class);
    }

    @Test
    @DisplayName("an account that is locked while its owner logs in stays locked")
    void lockedMeanwhile() {
        directory.add("jdoe");
        UserEntity account = ldapAccount("jdoe", "ACTIVE");
        ldapAccount("JDoe", "ACTIVE");
        login("JDoe");

        account.setStatus("LOCKED"); // Nobody has been told, as if another instance had done it.

        assertRefused("JDoe");
        assertThat(account.getStatus()).isEqualTo("LOCKED");
    }

    @Test
    @DisplayName("without an answer about the other accounts nobody logs in, and a session goes on for now")
    void noAnswer() {
        directory.add("jdoe");
        ldapAccount("jdoe", "ACTIVE");
        ldapAccount("JDoe", "ACTIVE");
        directory.answersQuestions = false;

        assertRefused("JDoe");
        assertThat(sessions.ask("JDoe", TestDirectory.SERVER)).isInstanceOf(Answer.Unknown.class);
    }

    // ---- Different people ----

    @Test
    @DisplayName("names that are different for the directory are different people")
    void differentPeople() {
        directory.add("muller");
        directory.add("müller");
        ldapAccount("muller", "DISABLED");

        assertThat(login("müller").getName()).isEqualTo("müller");
        assertThat(login("Müller").getName()).isEqualTo("müller");
        assertRefused("Muller");

        directory.ignoring = name -> name;
        directory.add("max");
        directory.add("Max");
        ldapAccount("max", "DISABLED");
        assertThat(login("Max").getName()).as("if it does not ignore case").isEqualTo("Max");
        assertThat(sessions.ask("Max", TestDirectory.SERVER)).isInstanceOf(Answer.Confirmed.class);
    }

    @Test
    @DisplayName("a name that two entries have does not lead to the account of the other one")
    void nameOfTwoEntries() {
        LdapUserInfo first = directory.add("boss", "p");
        directory.add("boss");
        ldapAccount("boss", "ACTIVE");

        assertThat(first.names().getFirst()).isEqualTo("boss");
        assertRefused("p");
    }

    @Test
    @DisplayName("a locked account whose name leads to two entries is locked for both")
    void lockedNameOfTwoEntries() {
        directory.add("jdoe");
        directory.add("jdoe");
        UserEntity account = ldapAccount("jdoe", "ACTIVE");
        ldapAccount("JDoe", "ACTIVE");
        assertThat(login("JDoe").getName()).isEqualTo("JDoe");

        account.setStatus("LOCKED");
        changed();

        assertRefused("JDoe");
        assertRefused("jDOE");
        assertThat(sessions.ask("JDoe", TestDirectory.SERVER)).isInstanceOf(Answer.Locked.class);
    }

    // ---- Several names, or none ----

    @Test
    @DisplayName("all names of an entry are the same person")
    void severalNames() {
        directory.add("jane.doe", "jdoe");

        assertThat(login("jdoe").getName()).isEqualTo("jane.doe");
        ldapAccount("jdoe", "ACTIVE");
        assertThat(login("jdoe").getName()).isEqualTo("jdoe");
        ldapAccount("jdoe", "LOCKED");
        assertRefused("jdoe");
        assertRefused("jane.doe");
        assertThat(sessions.ask("jane.doe", TestDirectory.SERVER)).isInstanceOf(Answer.Locked.class);
    }

    @Test
    @DisplayName("if the directory does not tell the name, existing accounts can be used, and no new one is made")
    void namelessEntry() {
        directory.add("jdoe");
        directory.add("newcomer");
        directory.tellsNames = false;
        UserEntity account = ldapAccount("jdoe", "ACTIVE");

        assertThat(login("jdoe").getName()).isEqualTo("jdoe");
        assertThat(login("JDoe").getName()).isEqualTo("jdoe");
        assertRefused("newcomer");

        account.setStatus("DISABLED");
        changed();
        assertRefused("JDoe");
    }

    // ---- Local accounts ----

    @Test
    @DisplayName("a name from the directory never leads to a local account")
    void localAccount() {
        directory.add(Set.of("nx-admin"), "admin");
        UserEntity local = tables.user("admin", "nx-admin");
        local.setPasswordHash(encoder.encode("local-secret"));
        changed();

        for (String spelling : List.of("admin", "Admin", "admin ", "ADMIN")) {
            assertRefused(spelling);
        }
        directory.add("Root");
        tables.user("root", "nx-admin");
        changed();
        assertRefused("Root");
        assertRefused("ROOT");
        assertThat(local.getSource()).isEqualTo("default");
        assertThat(provider.authenticate(new UsernamePasswordAuthenticationToken("admin", "local-secret")).getName())
                .isEqualTo("admin");
        assertThatThrownBy(() -> provider.authenticate(new UsernamePasswordAuthenticationToken("Admin", "local-secret")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    @DisplayName("an LDAP account that is called like a local one from before the update keeps working on its own")
    void besideALocalAccount() {
        directory.add("admin");
        tables.user("admin", "nx-admin").setStatus("LOCKED");
        ldapAccount("Admin", "ACTIVE");

        for (String spelling : List.of("Admin", "ADMIN")) {
            Authentication login = login(spelling);
            assertThat(login.getName()).isEqualTo("Admin");
            assertThat(login.getAuthorities()).extracting(Object::toString).contains("ROLE_role of Admin");
        }
        assertThat(((DirectoryCheck) login("Admin").getDetails()).accounts()).containsExactly("Admin");
        assertRefused("admin");
    }

    @Test
    @DisplayName("a local account of another person with a similar name is no reason to refuse anybody")
    void similarLocalAccount() {
        directory.add("müller");
        tables.user("muller", "nx-viewer");
        changed();

        assertThat(login("müller").getName()).isEqualTo("müller");
    }

    // ---- What it costs ----

    @Test
    @DisplayName("the directory is asked about other accounts only if there are any")
    void questions() {
        directory.add("jdoe");
        login("jdoe");
        login("JDOE");
        login("jdoe");
        assertThat(directory.questions).as("whether JDOE is jdoe").isEqualTo(1);
    }
}
