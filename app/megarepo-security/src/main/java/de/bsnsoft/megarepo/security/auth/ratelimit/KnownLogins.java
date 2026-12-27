package de.bsnsoft.megarepo.security.auth.ratelimit;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Remembers from which addresses an account has logged in, across restarts and for all
 * instances. {@link LoginRateLimiter} does not count wrong passwords against those.
 */
@Component
public class KnownLogins {

    private static final Logger log = LoggerFactory.getLogger(KnownLogins.class);

    private static final int DAYS_TO_KEEP = 90;

    private record Login(String account, String address) {}

    private final JdbcTemplate database;

    /** Logins written not long ago, so that a build with a thousand requests writes one row. */
    private final Cache<Login, Boolean> known =
            CacheBuilder.newBuilder().maximumSize(50_000).expireAfterWrite(Duration.ofHours(12)).build();

    /** Whoever sends wrong passwords must not cause a query with each of them. */
    private final Cache<Login, Boolean> unknown =
            CacheBuilder.newBuilder().maximumSize(50_000).expireAfterWrite(Duration.ofSeconds(30)).build();

    public KnownLogins(JdbcTemplate database) {
        this.database = database;
    }

    /** @param userId the account as it is stored, not as it was typed */
    void remember(String userId, String address) {
        var login = new Login(userId, address);
        if (known.asMap().putIfAbsent(login, true) != null) {
            return;
        }
        unknown.invalidate(login);
        try {
            database.update("""
                    INSERT INTO known_logins (user_id, address) VALUES (?, ?)
                    ON CONFLICT (user_id, address) DO UPDATE SET last_login = NOW()""", userId, address);
        } catch (DataAccessException e) {
            // Known to this instance until it is restarted. No reason to refuse a right password.
            log.warn("Could not store from where '{}' has logged in: {}", userId, e.getMessage());
        }
    }

    /**
     * Whether the account that this name stands for has logged in from there. "Admin" from a
     * directory and the local account "admin" are two accounts, and what one of them has done says
     * nothing about the other: it could guess the password of the other without being slowed down.
     *
     * @param account as it was typed
     */
    boolean isKnown(String account, String address) {
        var login = new Login(account, address);
        if (known.getIfPresent(login) != null) {
            return true;
        }
        if (unknown.getIfPresent(login) != null) {
            return false;
        }
        boolean found;
        try {
            found = Boolean.TRUE.equals(database.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM known_logins JOIN users USING (user_id)
                        WHERE lower(user_id) = lower(?) AND address = ?
                          AND (user_id = ?
                               OR source = 'ldap' AND NOT EXISTS (
                                   SELECT 1 FROM users WHERE user_id = ? AND source <> 'ldap')))""",
                    Boolean.class, account, address, account, account));
        } catch (DataAccessException e) {
            log.warn("Could not look up from where '{}' has logged in: {}", account, e.getMessage());
            found = false;
        }
        (found ? known : unknown).put(login, true);
        return found;
    }

    void deleteOld() {
        int deleted = database.update(
                "DELETE FROM known_logins WHERE last_login < NOW() - make_interval(days => ?)", DAYS_TO_KEEP);
        if (deleted > 0) {
            log.info("Forgot {} address(es) nobody has logged in from for {} days", deleted, DAYS_TO_KEEP);
        }
    }
}
