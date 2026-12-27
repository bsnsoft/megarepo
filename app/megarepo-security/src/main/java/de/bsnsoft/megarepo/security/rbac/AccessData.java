package de.bsnsoft.megarepo.security.rbac;

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.UncheckedExecutionException;
import de.bsnsoft.megarepo.core.security.UserStatus;
import de.bsnsoft.megarepo.database.entity.PrivilegeEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryPermissionSettingsEntity;
import de.bsnsoft.megarepo.database.repository.PrivilegeJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryPermissionSettingsJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoleJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoleJpaRepository.RoleItem;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository.AccountName;
import de.bsnsoft.megarepo.security.auth.AccountNames;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

/**
 * What every request needs from the database to be authorized, kept in memory.
 *
 * <p>The checks run on every download, so they must not cost a query each. Nothing is kept
 * longer than {@link #MAX_AGE}: that is how long a change made on another instance, or
 * directly in the database, takes to have an effect here. A change made on this instance has
 * one at once.
 *
 * <p>If the database cannot be read, the request fails. Carrying on with old data would let
 * somebody in whose access has just been withdrawn.
 */
@Component
public class AccessData {

    /** Withdrawn access has to end within a minute. */
    static final Duration MAX_AGE = Duration.ofSeconds(30);

    /** Accounts, or repositories, that are in use at the same time. More only means more queries. */
    private static final int MAX_ENTRIES = 10_000;

    private static final Set<String> USABLE = Set.of(UserStatus.ACTIVE.name(), UserStatus.CHANGE_PASSWORD.name());

    private final RepositoryPermissionSettingsJpaRepository settingsRepository;
    private final RoleJpaRepository roleRepository;
    private final PrivilegeJpaRepository privilegeRepository;
    private final UserJpaRepository userRepository;
    private final RepositoryJpaRepository repositoryRepository;

    /**
     * What is known until the next change on this instance, which starts with a new one. Emptying
     * the old one would not do: a query that ran while something was changed puts its result, the
     * state from before, into the cache it was started for.
     */
    private record Known(
            Cache<String, Boolean> enforced,
            Cache<String, Map<String, Set<Grant>>> grants,
            Cache<String, Optional<Account>> accounts,
            Cache<String, Names> names,
            Cache<String, String> formats) {

        private Known(Ticker ticker) {
            this(cache(ticker), cache(ticker), cache(ticker), cache(ticker), cache(ticker));
        }
    }

    /**
     * The names of all accounts.
     *
     * @param alike  the accounts whose names a directory may take for the same, by {@link AccountNames#comparable}
     * @param locked the accounts from a directory that are locked or disabled
     */
    private record Names(Map<String, List<AccountName>> alike, Set<String> locked) {}

    private final Ticker ticker;
    private volatile Known known;

    @Autowired
    public AccessData(
            RepositoryPermissionSettingsJpaRepository settingsRepository,
            RoleJpaRepository roleRepository,
            PrivilegeJpaRepository privilegeRepository,
            UserJpaRepository userRepository,
            RepositoryJpaRepository repositoryRepository) {
        this(settingsRepository, roleRepository, privilegeRepository, userRepository, repositoryRepository,
                Ticker.systemTicker());
    }

    AccessData(
            RepositoryPermissionSettingsJpaRepository settingsRepository,
            RoleJpaRepository roleRepository,
            PrivilegeJpaRepository privilegeRepository,
            UserJpaRepository userRepository,
            RepositoryJpaRepository repositoryRepository,
            Ticker ticker) {
        this.settingsRepository = settingsRepository;
        this.roleRepository = roleRepository;
        this.privilegeRepository = privilegeRepository;
        this.userRepository = userRepository;
        this.repositoryRepository = repositoryRepository;
        this.ticker = ticker;
        this.known = new Known(ticker);
    }

    /**
     * Whether privileges for repositories count. V25 writes the setting, so without one
     * something is wrong with the database, and then they do.
     */
    public boolean permissionsEnforced() {
        return get(known.enforced(), "", () -> settingsRepository
                .findById(RepositoryPermissionSettingsEntity.ID)
                .map(RepositoryPermissionSettingsEntity::isEnforced)
                .orElse(true));
    }

    /** What each role allows, nested roles included. */
    Map<String, Set<Grant>> grantsByRole() {
        return get(known.grants(), "", this::loadGrants);
    }

    /** Empty if there is no such account, or if it is locked or disabled. */
    public Optional<Account> account(String userId) {
        return get(known.accounts(), userId, () -> userRepository
                .findById(userId)
                .filter(user -> USABLE.contains(user.getStatus()))
                .map(Account::of));
    }

    /** The same, read from the database now. For a login, which may follow a change by seconds. */
    public Optional<Account> currentAccount(String userId) {
        known.accounts().invalidate(userId);
        return account(userId);
    }

    public boolean isAccount(String userId) {
        return accountsLike(List.of(userId)).stream().anyMatch(account -> account.getUserId().equals(userId));
    }

    /**
     * The accounts, local ones as well, that a directory may mean by one of these names. Only the
     * directory can say which of them it does.
     */
    public List<AccountName> accountsLike(Collection<String> names) {
        Map<String, List<AccountName>> alike = names().alike();
        return names.stream()
                .map(AccountNames::comparable)
                .distinct()
                .flatMap(name -> alike.getOrDefault(name, List.of()).stream())
                .toList();
    }

    /** The same, read from the database now. For who is about to create one. */
    public List<AccountName> currentAccountsLike(Collection<String> names) {
        known.names().invalidateAll();
        return accountsLike(names);
    }

    /**
     * Whether an account from a directory must not be used because the person has another one, which
     * is locked.
     *
     * @param accounts all accounts of the person, as the directory has said; {@code null} if it has
     *     not been asked. Then a locked account counts if it may be one of them
     */
    public boolean isLockedUnderAnotherName(Account account, Collection<String> accounts) {
        if (!account.fromDirectory()) {
            return false;
        }
        Set<String> locked = names().locked();
        return !locked.isEmpty() && (accounts != null
                ? accounts.stream()
                : accountsLike(List.of(account.userId())).stream().map(AccountName::getUserId))
                .anyMatch(locked::contains);
    }

    private Names names() {
        return get(known.names(), "", () -> {
            List<AccountName> all = userRepository.findAllNames();
            return new Names(
                    all.stream().collect(Collectors.groupingBy(
                            account -> AccountNames.comparable(account.getUserId()))),
                    all.stream()
                            .filter(account -> Account.isFromDirectory(account.getSource()))
                            .filter(account -> !USABLE.contains(account.getStatus()))
                            .map(AccountName::getUserId)
                            .collect(Collectors.toUnmodifiableSet()));
        });
    }

    /** Empty if there is no such repository. That is not remembered, it may be created next. */
    Optional<String> formatOf(String repositoryName) {
        Cache<String, String> formats = known.formats();
        String remembered = formats.getIfPresent(repositoryName);
        if (remembered != null) {
            return Optional.of(remembered);
        }
        Optional<String> format = repositoryRepository.findByName(repositoryName).map(RepositoryEntity::getFormat);
        format.ifPresent(value -> formats.put(repositoryName, value));
        return format;
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void forget(AccessChangedEvent event) {
        known = new Known(ticker);
    }

    private Map<String, Set<Grant>> loadGrants() {
        Map<String, PrivilegeEntity> described = new HashMap<>();
        privilegeRepository.findAll().forEach(privilege -> described.put(privilege.getName(), privilege));

        Map<String, Set<Grant>> own = new HashMap<>();
        for (RoleItem privilege : roleRepository.findAllPrivileges()) {
            PrivilegeEntity entity = described.get(privilege.getItem());
            Optional<Grant> grant = entity != null ? Grant.fromEntity(entity) : Grant.fromName(privilege.getItem());
            grant.ifPresent(value ->
                    own.computeIfAbsent(privilege.getRoleId(), role -> new HashSet<>()).add(value));
        }
        Map<String, Set<String>> nested = new HashMap<>();
        for (RoleItem role : roleRepository.findAllNestedRoles()) {
            nested.computeIfAbsent(role.getRoleId(), parent -> new HashSet<>()).add(role.getItem());
        }

        Map<String, Set<Grant>> effective = new HashMap<>();
        Set<String> roles = new HashSet<>(own.keySet());
        roles.addAll(nested.keySet());
        for (String role : roles) {
            Set<Grant> collected = new HashSet<>();
            for (String member : withNested(role, nested)) {
                collected.addAll(own.getOrDefault(member, Set.of()));
            }
            effective.put(role, Set.copyOf(collected));
        }
        return Map.copyOf(effective);
    }

    /** The role and everything below it. Roles can be nested in a circle. */
    private static Collection<String> withNested(String role, Map<String, Set<String>> nested) {
        Set<String> found = new HashSet<>();
        ArrayDeque<String> open = new ArrayDeque<>(List.of(role));
        while (!open.isEmpty()) {
            String next = open.pop();
            if (found.add(next)) {
                open.addAll(nested.getOrDefault(next, Set.of()));
            }
        }
        return found;
    }

    private static <T> Cache<String, T> cache(Ticker ticker) {
        return CacheBuilder.newBuilder()
                .expireAfterWrite(MAX_AGE)
                .maximumSize(MAX_ENTRIES)
                .ticker(ticker)
                .build();
    }

    private static <T> T get(Cache<String, T> cache, String key, Callable<T> loader) {
        try {
            return cache.get(key, loader);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        } catch (UncheckedExecutionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : e;
        }
    }
}
