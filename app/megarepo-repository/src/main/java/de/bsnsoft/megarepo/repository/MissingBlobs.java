package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Finds assets that are listed in the database but whose content is gone, or that need
 * others which are gone.
 *
 * <p>Clients get a 404 for them. Earlier versions could cause this in several ways, and a
 * restored backup or a lost volume does as well. This only looks: what is right depends on
 * where the file can come from, so nothing is deleted or changed here.
 */
@Service
public class MissingBlobs {

    private static final int BATCH = 500;

    /** An S3 store is asked over the network for every asset, and a proxy in front of MegaRepo waits for one minute. */
    private static final Duration LONGEST_CALL = Duration.ofSeconds(20);

    private static final UUID START = new UUID(0, 0);

    private final JdbcTemplate jdbcTemplate;
    private final BlobStoreManager blobStoreManager;
    private final Map<String, AssetParts> parts;

    @Autowired
    public MissingBlobs(
            JdbcTemplate jdbcTemplate, BlobStoreManager blobStoreManager, ObjectProvider<AssetParts> parts) {
        this(jdbcTemplate, blobStoreManager, parts.stream().toList());
    }

    MissingBlobs(JdbcTemplate jdbcTemplate, BlobStoreManager blobStoreManager, List<AssetParts> parts) {
        this.jdbcTemplate = jdbcTemplate;
        this.blobStoreManager = blobStoreManager;
        this.parts = parts.stream().collect(Collectors.toMap(AssetParts::format, Function.identity()));
    }

    /**
     * @param missingParts what the asset needs and the repository does not have; empty if it is
     *     the content of the asset itself that is missing
     */
    public record MissingBlob(
            UUID assetId,
            String repository,
            String format,
            String path,
            String blobRef,
            Long size,
            Instant lastModified,
            List<String> missingParts) {}

    private record Asset(MissingBlob description, UUID repositoryId, boolean hosted) {}

    /**
     * @param missing the damaged assets among those checked
     * @param checked how many assets this call has looked at
     * @param next    where to continue, {@code null} if that were all
     */
    public record Result(List<MissingBlob> missing, int checked, UUID next) {}

    /**
     * Checks assets until all are done or the time for one call is over.
     *
     * @param repositoryId only this repository, {@code null} for all
     * @param after        {@link Result#next} of the call before, {@code null} to start
     */
    public Result find(UUID repositoryId, UUID after) {
        return find(repositoryId, after, LONGEST_CALL);
    }

    Result find(UUID repositoryId, UUID after, Duration timeLimit) {
        Instant end = Instant.now().plus(timeLimit);
        List<MissingBlob> missing = new ArrayList<>();
        int checked = 0;
        UUID position = after == null ? START : after;
        while (true) {
            List<Asset> batch = nextAssets(repositoryId, position);
            for (Asset asset : batch) {
                check(asset).ifPresent(missing::add);
                checked++;
                position = asset.description().assetId();
                if (Instant.now().isAfter(end)) {
                    return new Result(missing, checked, position);
                }
            }
            if (batch.size() < BATCH) {
                return new Result(missing, checked, null);
            }
        }
    }

    private Optional<MissingBlob> check(Asset asset) {
        MissingBlob found = asset.description();
        if (!hasContent(found.blobRef())) {
            return Optional.of(found);
        }
        // A proxy fetches the parts when somebody asks for them.
        AssetParts format = asset.hosted() ? parts.get(found.format()) : null;
        List<String> missingParts = format == null
                ? List.of()
                : format.missingParts(asset.repositoryId(), found.path(), found.blobRef());
        return missingParts.isEmpty()
                ? Optional.empty()
                : Optional.of(new MissingBlob(
                        found.assetId(), found.repository(), found.format(), found.path(), found.blobRef(),
                        found.size(), found.lastModified(), missingParts));
    }

    private List<Asset> nextAssets(UUID repositoryId, UUID after) {
        String select = """
                SELECT a.id, r.name, a.format, a.path, a.blob_ref, a.size, a.last_modified, a.repository_id, r.type
                FROM assets a JOIN repositories r ON r.id = a.repository_id
                WHERE a.id > ? AND a.blob_ref IS NOT NULL %s
                ORDER BY a.id LIMIT ?
                """.formatted(repositoryId == null ? "" : "AND a.repository_id = ?");
        Object[] arguments = repositoryId == null
                ? new Object[] {after, BATCH}
                : new Object[] {after, repositoryId, BATCH};
        return jdbcTemplate.query(
                select,
                (rs, number) -> new Asset(
                        new MissingBlob(
                                rs.getObject(1, UUID.class),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getObject(6, Long.class),
                                rs.getTimestamp(7).toInstant(),
                                List.of()),
                        rs.getObject(8, UUID.class),
                        "HOSTED".equals(rs.getString(9))),
                arguments);
    }

    /** A store that does not answer is an error of this check, not a missing blob. */
    private boolean hasContent(String blobRef) {
        BlobRef ref = BlobRef.parse(blobRef);
        BlobStore store;
        try {
            store = blobStoreManager.get(ref.blobStoreName());
        } catch (IllegalArgumentException e) {
            // The store has been removed from the configuration.
            return false;
        }
        return store.exists(ref);
    }
}
