package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.rbac.AccessChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The roles of accounts from a directory. They come from two sides: the groups of the account
 * there, and an administrator here. What the groups give, they also take away; what somebody has
 * assigned by hand stays.
 *
 * <p>{@code user_roles} has all roles of an account and is the only table that counts for what it
 * may do. {@code directory_roles} remembers which of them came from the groups. A role that
 * comes from both sides is treated as assigned by hand.
 *
 * <p>For roles from before version 0.12.0 nobody knows where they came from. They are in
 * {@code directory_roles} as not confirmed until the account logs in: those its groups give are
 * from the groups, all others are kept as if assigned by hand, and the log names them.
 */
@Component
class DirectoryRoles {

    private static final Logger log = LoggerFactory.getLogger(DirectoryRoles.class);

    /** For accounts whose groups give no role. */
    private static final String DEFAULT_ROLE = "nx-viewer";

    private final UserJpaRepository users;
    private final JdbcTemplate database;
    private final ApplicationEventPublisher events;

    DirectoryRoles(UserJpaRepository users, JdbcTemplate database, ApplicationEventPublisher events) {
        this.users = users;
        this.database = database;
        this.events = events;
    }

    /**
     * Sets the roles of an account that has just logged in, and stores it. A change counts for the
     * sessions it already has as well, see {@link AccessChangedEvent}.
     *
     * @param user   with the roles it had so far
     * @param isNew  whether it is not stored yet
     * @param groups the names of its groups, {@code null} if groups are not mapped to roles
     */
    @Transactional
    public UserEntity save(UserEntity user, boolean isNew, Set<String> groups) {
        if (groups == null && !isNew) {
            return users.save(user);
        }
        String userId = user.getUserId();
        Map<String, Boolean> before = isNew ? Map.of() : fromDirectory(userId);
        Set<String> byHand = new HashSet<>(user.getRoles());
        before.forEach((role, confirmed) -> {
            if (confirmed) {
                byHand.remove(role);
            }
        });

        Set<String> now = groups == null ? Set.of() : existing(groups);
        if (now.isEmpty() && (isNew || before.containsValue(true) || before.containsKey(DEFAULT_ROLE))) {
            now = Set.of(DEFAULT_ROLE);
        }
        for (String role : now) {
            if (before.containsKey(role)) {
                byHand.remove(role);
            }
        }
        reportUnexplained(userId, before, now, byHand);

        var roles = new HashSet<>(byHand);
        roles.addAll(now);
        if (!roles.equals(user.getRoles())) {
            if (!isNew) {
                log.info("The roles of '{}' change from {} to {} with its groups in the directory",
                        userId, new TreeSet<>(user.getRoles()), new TreeSet<>(roles));
            }
            user.setRoles(roles);
            events.publishEvent(new AccessChangedEvent());
        }
        UserEntity saved = users.save(user);

        var confirmed = new HashMap<String, Boolean>();
        now.stream().filter(role -> !byHand.contains(role)).forEach(role -> confirmed.put(role, true));
        if (!confirmed.equals(before)) {
            users.flush(); // The rows below refer to the account.
            store(userId, confirmed.keySet());
        }
        return saved;
    }

    /** The same for an account that keeps its session: nothing about it changes but its roles. */
    @Transactional
    public void update(String userId, Set<String> groups) {
        users.findById(userId).ifPresent(user -> save(user, false, groups));
    }

    private static void reportUnexplained(
            String userId, Map<String, Boolean> before, Set<String> now, Set<String> byHand) {
        var unexplained = new TreeSet<String>();
        before.forEach((role, confirmed) -> {
            if (!confirmed && !now.contains(role) && byHand.contains(role)) {
                unexplained.add(role);
            }
        });
        if (!unexplained.isEmpty()) {
            log.warn("'{}' has the roles {}, which its groups in the directory do not give. They are kept, because "
                    + "they may have been assigned by hand. Take them away under Security → Users if they are left "
                    + "over from a former group.", userId, unexplained);
        }
    }

    /** Most groups of a directory have nothing to do with MegaRepo, so there is no role of their name. */
    private Set<String> existing(Set<String> names) {
        if (names.isEmpty()) {
            return Set.of();
        }
        List<String> found = database.queryForList(
                "SELECT id FROM roles WHERE id = ANY (?)", String.class, (Object) names.toArray(String[]::new));
        return new TreeSet<>(found);
    }

    /** @return the roles from the groups, and whether that is certain */
    private Map<String, Boolean> fromDirectory(String userId) {
        var roles = new HashMap<String, Boolean>();
        database.query("SELECT role_id, confirmed FROM directory_roles WHERE user_id = ?",
                row -> {
                    roles.put(row.getString("role_id"), row.getBoolean("confirmed"));
                }, userId);
        return roles;
    }

    private void store(String userId, Set<String> roles) {
        database.update("DELETE FROM directory_roles WHERE user_id = ?", userId);
        roles.forEach(role -> database.update(
                "INSERT INTO directory_roles (user_id, role_id, confirmed) VALUES (?, ?, TRUE) "
                        + "ON CONFLICT (user_id, role_id) DO UPDATE SET confirmed = TRUE", userId, role));
    }
}
