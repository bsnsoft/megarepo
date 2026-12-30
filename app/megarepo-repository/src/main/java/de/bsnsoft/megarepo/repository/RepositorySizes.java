package de.bsnsoft.megarepo.repository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * How much there is in the repositories.
 *
 * <p>The web UI shows this on most pages, and monitoring asks for it several times a minute. The
 * database has to go through all assets for it, so there is one query for all repositories. If that
 * takes long because there are many assets, its result is used again for ten times as long, and a
 * minute at most. In installations of an ordinary size the figures are always current.
 */
@Component
public class RepositorySizes {

    /** What is faster than this is asked for every time. */
    private static final Duration LONG = Duration.ofMillis(200);
    private static final int REST = 10;
    private static final Duration OLDEST = Duration.ofMinutes(1);

    /** @param bytes the files as clients see them. If two of them share a blob, it counts twice */
    public record Size(long components, long assets, long bytes) {

        static final Size NOTHING = new Size(0, 0, 0);

        Size plus(Size other) {
            return new Size(components + other.components, assets + other.assets, bytes + other.bytes);
        }
    }

    /** All repositories at one moment. */
    public record Sizes(Map<UUID, Size> byRepository) {

        public Size of(UUID repositoryId) {
            return byRepository.getOrDefault(repositoryId, Size.NOTHING);
        }

        /** @return those of the repositories together */
        public Size of(Collection<UUID> repositoryIds) {
            return repositoryIds.stream().map(this::of).reduce(Size.NOTHING, Size::plus);
        }

        public Size total() {
            return byRepository.values().stream().reduce(Size.NOTHING, Size::plus);
        }
    }

    private record Counted(Sizes sizes, long validUntil) {}

    private final JdbcTemplate jdbc;
    private final LongSupplier clock;
    private volatile Counted last;

    @Autowired
    public RepositorySizes(JdbcTemplate jdbc) {
        this(jdbc, System::nanoTime);
    }

    /** Test seam. */
    RepositorySizes(JdbcTemplate jdbc, LongSupplier clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Of one repository, always as it is now. */
    public Size of(UUID repositoryId) {
        return jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM components WHERE repository_id = ?), COUNT(*), COALESCE(SUM(size), 0)
                FROM assets WHERE repository_id = ?
                """,
                (row, number) -> new Size(row.getLong(1), row.getLong(2), row.getLong(3)),
                repositoryId, repositoryId);
    }

    /** Of all repositories, a minute old at most. */
    public Sizes current() {
        // Without a lock: if the database hangs, a request does not wait for all others before it as well.
        Counted known = last;
        long start = clock.getAsLong();
        if (known != null && known.validUntil() - start > 0) {
            return known.sizes();
        }
        Sizes sizes = count();
        long end = clock.getAsLong();
        long took = end - start;
        last = took < LONG.toNanos()
                ? null
                : new Counted(sizes, end + Math.min(took * REST, OLDEST.toNanos()));
        return sizes;
    }

    private Sizes count() {
        var sizes = new HashMap<UUID, Size>();
        jdbc.query("""
                SELECT r.id, COALESCE(c.count, 0), COALESCE(a.count, 0), COALESCE(a.bytes, 0)
                FROM repositories r
                LEFT JOIN (SELECT repository_id, COUNT(*) AS count FROM components GROUP BY repository_id) c
                    ON c.repository_id = r.id
                LEFT JOIN (SELECT repository_id, COUNT(*) AS count, SUM(size) AS bytes FROM assets GROUP BY repository_id) a
                    ON a.repository_id = r.id
                """, row -> {
            sizes.put(row.getObject(1, UUID.class), new Size(row.getLong(2), row.getLong(3), row.getLong(4)));
        });
        return new Sizes(sizes);
    }
}
