package de.bsnsoft.megarepo.security.ldap;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository.AccountName;
import de.bsnsoft.megarepo.security.auth.DirectoryCheck;
import de.bsnsoft.megarepo.security.auth.VerifiedPasswords.Login;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Names;
import de.bsnsoft.megarepo.security.rbac.AccessData;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import javax.naming.NamingException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Which accounts belong to an entry of a directory, and which one its owner logs in to.
 *
 * <p>What somebody types does not name them reliably: a directory finds an entry under many
 * spellings of its name, and under each of its names if it has several. So the entry counts. An
 * account belongs to it if the directory finds the same entry under the name of the account, and
 * a new account gets the name that the entry has in the directory.
 *
 * <p>Versions before 0.12.0 made an account for each spelling, so an entry can have several. They
 * all keep their names and roles, but they are one person: if one is locked, none can be used.
 *
 * <p>A local account never belongs to an entry, whatever it is called.
 */
@Component
class DirectoryAccounts {

    private static final Logger log = LoggerFactory.getLogger(DirectoryAccounts.class);

    private final LdapAuthenticationService directory;
    private final AccessData accessData;
    private final UserJpaRepository users;
    private final DirectoryRoles roles;
    private final PasswordEncoder passwordEncoder;
    private final TransactionOperations transaction;

    /** Build tools try again and again. The log says it once an hour. */
    private final Cache<String, Boolean> reported =
            CacheBuilder.newBuilder().maximumSize(10_000).expireAfterWrite(Duration.ofHours(1)).build();

    DirectoryAccounts(
            LdapAuthenticationService directory,
            AccessData accessData,
            UserJpaRepository users,
            DirectoryRoles roles,
            PasswordEncoder passwordEncoder,
            TransactionOperations transaction) {
        this.directory = directory;
        this.accessData = accessData;
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.transaction = transaction;
    }

    /**
     * The accounts that go by a name of the entry.
     *
     * @param own    those from a directory. They belong to it
     * @param shared those from a directory whose name also leads to other entries. Nobody gets into
     *     one of them because of that, but if one is locked, this entry may be the one that is meant
     * @param local  those that are not from a directory
     */
    record Found(List<AccountName> own, List<AccountName> shared, List<AccountName> local) {

        /** Those that are locked together: if one is, none can be used. */
        Set<String> names() {
            return Stream.concat(own.stream(), shared.stream())
                    .map(AccountName::getUserId)
                    .collect(Collectors.toCollection(TreeSet::new));
        }

        Optional<AccountName> locked() {
            return Stream.concat(own.stream(), shared.stream())
                    .filter(account -> isLocked(account.getStatus()))
                    .findFirst();
        }
    }

    /**
     * Finds the accounts of an entry.
     *
     * @param foundBy the name under which the directory has just found the entry
     * @throws NamingException if the directory does not answer. Then nothing is known
     */
    Found find(LdapUserInfo entry, String foundBy) throws NamingException {
        return find(entry, foundBy, accessData.accountsLike(namesOf(entry, foundBy)));
    }

    private Found find(LdapUserInfo entry, String foundBy, List<AccountName> alike) throws NamingException {
        Set<String> toAsk = alike.stream()
                .map(AccountName::getUserId)
                .filter(name -> !name.equals(foundBy))
                .collect(Collectors.toCollection(TreeSet::new));
        Names names = directory.namesOf(entry, toAsk);
        var found = new Found(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (AccountName account : alike) {
            String name = account.getUserId();
            boolean ofEntry = name.equals(foundBy) || names.ofEntry().contains(name);
            if (!ofEntry && !names.ambiguous().contains(name)) {
                continue; // Somebody else, or nobody any more.
            }
            if (!Account.isFromDirectory(account.getSource())) {
                found.local().add(account);
            } else {
                (ofEntry ? found.own() : found.shared()).add(account);
            }
        }
        return found;
    }

    private static List<String> namesOf(LdapUserInfo entry, String foundBy) {
        List<String> names = new ArrayList<>(entry.names());
        names.add(foundBy);
        return names;
    }

    /**
     * Logs somebody in whose password the directory has confirmed, and stores what it says about
     * them. Creates an account if they have none.
     *
     * @throws BadCredentialsException if they must not log in
     * @throws NamingException if the directory does not answer
     */
    Login signIn(LdapUserInfo entry, String typed) throws NamingException {
        Found found = find(entry, typed);
        if (found.own().isEmpty()) {
            // About to create one. Another instance may have done so since the names were read.
            found = find(entry, typed, accessData.currentAccountsLike(namesOf(entry, typed)));
        }
        if (found.own().size() > 1) {
            report(Level.INFO, "The accounts {} belong to one person: the directory finds {} for each of them. If one is "
                    + "locked, none can be used", found.names(), entry.dn());
        }

        Set<String> own = found.own().stream().map(AccountName::getUserId).collect(Collectors.toSet());
        String newName = own.isEmpty() ? nameForNewAccount(entry, typed, found.local()) : null;
        Set<String> together = found.names();
        if (newName != null) {
            together.add(newName);
        }
        UserEntity account = transaction.execute(status -> store(together, own, newName, entry, typed));
        return new Login(Account.of(account), new DirectoryCheck(entry.server(), Instant.now(), Set.copyOf(together)));
    }

    /**
     * Without a name from the directory there is no new account. The one that was typed could be
     * another spelling for somebody whose account is locked, and nobody would notice.
     */
    private String nameForNewAccount(LdapUserInfo entry, String typed, List<AccountName> local) {
        if (entry.names().isEmpty()) {
            report(Level.WARN, "'{}' gets no account: the directory does not tell the name of {}. The account in the settings of the "
                    + "LDAP server has to be allowed to read the attribute with the user name", typed, entry.dn());
            throw refused();
        }
        if (!local.isEmpty()) {
            report(Level.WARN, "'{}' gets no account: for the directory that is the same name as '{}', which is a local account. "
                    + "Delete the local account if it is meant to be the same person", typed, local.getFirst().getUserId());
            throw refused();
        }
        return entry.names().getFirst();
    }

    /**
     * With the rows locked, because an administrator may be locking an account at this moment.
     *
     * @param together the accounts of which none may be locked, and the new one
     * @param own      the accounts to log in to
     * @param newName  the name for a new account if there is none, or else {@code null}
     */
    private UserEntity store(Set<String> together, Set<String> own, String newName, LdapUserInfo entry, String typed) {
        List<UserEntity> accounts = users.findAllForUpdate(together);
        for (UserEntity account : accounts) {
            if (isLocked(account.getStatus())) {
                reportLocked(typed, account.getUserId(), account.getStatus());
                throw new BadCredentialsException("User account is " + account.getStatus() + ": " + account.getUserId());
            }
        }
        if (newName != null) {
            if (accounts.stream().anyMatch(account -> account.getUserId().equals(newName))) {
                report(Level.WARN, "'{}' gets no account: '{}' is taken, but the directory does not find {} alone "
                        + "under that name", typed, newName, entry.dn());
                throw refused();
            }
            return roles.save(newAccount(entry), true, entry.groups());
        }
        UserEntity account = accounts.stream()
                .filter(candidate -> own.contains(candidate.getUserId()))
                .filter(candidate -> Account.isFromDirectory(candidate.getSource()))
                .min(byPreference(entry, typed))
                .orElseThrow(DirectoryAccounts::refused); // Deleted in this moment. The next login creates it.
        account.setEmail(entry.email());
        updateName(account, entry.displayName());
        account.setStatus(UserStatus.ACTIVE.name());
        account.setUpdatedAt(Instant.now());
        return roles.save(account, false, entry.groups());
    }

    /** Whoever has several keeps using the one they name. Otherwise that of the directory, or the oldest. */
    private static Comparator<UserEntity> byPreference(LdapUserInfo entry, String typed) {
        List<String> names = entry.names();
        return Comparator
                .comparing((UserEntity account) -> !account.getUserId().equals(typed))
                .thenComparing(account -> names.contains(account.getUserId())
                        ? names.indexOf(account.getUserId())
                        : names.size())
                .thenComparing(UserEntity::getCreatedAt)
                .thenComparing(UserEntity::getUserId);
    }

    private UserEntity newAccount(LdapUserInfo entry) {
        String userId = entry.names().getFirst();
        var account = new UserEntity();
        account.setUserId(userId);
        account.setEmail(entry.email() != null && !entry.email().isEmpty() ? entry.email() : userId + "@ldap");
        updateName(account, entry.displayName());
        account.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        account.setSource(Account.SOURCE_LDAP);
        account.setStatus(UserStatus.ACTIVE.name());
        account.setCreatedAt(Instant.now());
        account.setUpdatedAt(account.getCreatedAt());
        return account;
    }

    private static void updateName(UserEntity account, String displayName) {
        if (displayName != null && !displayName.isEmpty()) {
            String[] parts = displayName.split("\\s+", 2);
            account.setFirstName(parts[0]);
            account.setLastName(parts.length > 1 ? parts[1] : "");
        } else {
            account.setFirstName(Objects.requireNonNullElse(account.getUserId(), "LDAP"));
            account.setLastName("User");
        }
    }

    /** What the log says when an account cannot be used because of another one. */
    void reportLocked(String name, String locked, String status) {
        if (!name.equals(locked)) {
            report(Level.WARN, "'{}' cannot be used: it is the same person in the directory as the account '{}', which is {}",
                    name, locked, status);
        }
    }

    private static BadCredentialsException refused() {
        return new BadCredentialsException("Invalid credentials");
    }

    private void report(Level level, String message, Object... arguments) {
        if (reported.asMap().putIfAbsent(message + List.of(arguments), true) == null) {
            log.atLevel(level).log(message, arguments);
        }
    }

    static boolean isLocked(String status) {
        return UserStatus.LOCKED.name().equals(status) || UserStatus.DISABLED.name().equals(status);
    }
}
