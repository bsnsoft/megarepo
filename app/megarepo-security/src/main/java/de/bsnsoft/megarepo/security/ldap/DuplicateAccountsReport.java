package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository.AccountName;
import de.bsnsoft.megarepo.security.auth.AccountNames;
import de.bsnsoft.megarepo.security.rbac.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Names the accounts from a directory that probably belong to one person. Versions before 0.12.0
 * made one for each spelling of the name. Nothing is merged: only an administrator can know which of
 * them has the right roles.
 */
@Component
class DuplicateAccountsReport {

    private static final Logger log = LoggerFactory.getLogger(DuplicateAccountsReport.class);

    private final UserJpaRepository users;

    DuplicateAccountsReport(UserJpaRepository users) {
        this.users = users;
    }

    @EventListener(ApplicationReadyEvent.class)
    void explainAtStartup() {
        users.findAllNames().stream()
                .collect(Collectors.groupingBy(
                        account -> AccountNames.comparable(account.getUserId()), TreeMap::new, Collectors.toList()))
                .values()
                .forEach(DuplicateAccountsReport::explain);
    }

    private static void explain(List<AccountName> alike) {
        List<AccountName> fromDirectory =
                alike.stream().filter(account -> Account.isFromDirectory(account.getSource())).toList();
        if (fromDirectory.size() > 1) {
            boolean locked = fromDirectory.stream().anyMatch(account -> DirectoryAccounts.isLocked(account.getStatus()));
            log.warn("The names of the LDAP accounts {} differ only in what most directories ignore, so they probably "
                    + "belong to one person. {} See 'Several Accounts of One Person' in docs/admin-guide.md",
                    described(fromDirectory),
                    locked ? "Then none of them can be used, because one is locked."
                            : "Then none of them can be used as soon as one is locked.");
        }
        if (!fromDirectory.isEmpty() && fromDirectory.size() < alike.size()) {
            log.warn("The names of the LDAP accounts {} and the local accounts {} are easily mistaken for each other. They "
                    + "are different accounts, with roles of their own",
                    described(fromDirectory),
                    described(alike.stream().filter(account -> !fromDirectory.contains(account)).toList()));
        }
    }

    private static String described(List<AccountName> accounts) {
        return accounts.stream()
                .map(account -> "'%s' (%s)".formatted(account.getUserId(), account.getStatus()))
                .collect(Collectors.joining(", "));
    }
}
