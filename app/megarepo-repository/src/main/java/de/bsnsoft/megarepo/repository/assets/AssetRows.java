package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.database.converter.JsonbConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * The statements that create and delete assets and their components, and that give an asset its
 * content. There are no others: a format that has rules of its own for what it stores, as Docker
 * does, uses these as well.
 *
 * <p>All of them belong into a transaction, see {@link AssetStore#inTransaction}. Everybody locks
 * the component first and its assets after it, so that nobody waits in a circle.
 */
@Component
public class AssetRows {

    /** An asset as it is. */
    public record StoredRow(UUID id, String path, String blobRef, String sha256) {}

    /**
     * An asset as it is to be.
     *
     * @param componentId {@code null} leaves the asset with the component it has
     * @param checksums   by algorithm; those that are missing are not known
     * @param user        {@code null} leaves the name that is there
     */
    public record NewRow(
            UUID repositoryId,
            String format,
            UUID componentId,
            String path,
            String blobRef,
            String contentType,
            Long size,
            Map<String, String> checksums,
            boolean generated,
            String user,
            String ip) {}

    /** For a query that selects {@code id, path, blob_ref, checksum_sha256}. */
    public static final RowMapper<StoredRow> STORED_ROW = (rs, number) -> new StoredRow(
            rs.getObject("id", UUID.class),
            rs.getString("path"),
            rs.getString("blob_ref"),
            rs.getString("checksum_sha256"));

    private static final JsonbConverter JSON = new JsonbConverter();

    private final JdbcTemplate jdbc;

    public AssetRows(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Those of the paths that exist, locked until the transaction ends. Always in the same order,
     * for two transactions with several of them.
     */
    public List<StoredRow> lock(UUID repositoryId, Collection<String> paths) {
        if (paths.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                        SELECT id, path, blob_ref, checksum_sha256 FROM assets
                        WHERE repository_id = ? AND path = ANY (?)
                        ORDER BY id FOR NO KEY UPDATE
                        """,
                STORED_ROW, repositoryId, paths.toArray(String[]::new));
    }

    /**
     * Creates the asset, or changes the one at this path. Of two transactions that do so at the
     * same time, the second one waits and then finds the asset of the first.
     *
     * @param objection asked about the asset that is there, if there is one; what it returns keeps
     *     the asset as it is
     * @return the objection, if there was one
     */
    public <T> Optional<T> put(NewRow row, Function<StoredRow, Optional<T>> objection) {
        while (true) {
            List<StoredRow> existing = lock(row.repositoryId(), List.of(row.path()));
            if (!existing.isEmpty()) {
                Optional<T> objected = objection.apply(existing.getFirst());
                if (objected.isEmpty()) {
                    update(existing.getFirst().id(), row);
                }
                return objected;
            }
            if (insert(row)) {
                return Optional.empty();
            }
            // Somebody else has just created it.
        }
    }

    private void update(UUID id, NewRow row) {
        jdbc.update("""
                UPDATE assets SET component_id = COALESCE(?, component_id), blob_ref = ?, content_type = ?, size = ?,
                    checksum_md5 = ?, checksum_sha1 = ?, checksum_sha256 = ?, checksum_sha512 = ?, generated = ?,
                    created_by = COALESCE(?, created_by), created_by_ip = ?, last_modified = now(), updated_at = now()
                WHERE id = ?
                """,
                row.componentId(), row.blobRef(), row.contentType(), row.size(),
                row.checksums().get("md5"), row.checksums().get("sha1"),
                row.checksums().get("sha256"), row.checksums().get("sha512"),
                row.generated(), row.user(), row.ip(), id);
    }

    /** Notes that an asset has been fetched again and has not changed. */
    void renew(UUID id, UUID componentId, String contentType) {
        jdbc.update("""
                UPDATE assets SET component_id = COALESCE(?, component_id), content_type = ?,
                    last_modified = now(), updated_at = now()
                WHERE id = ?
                """, componentId, contentType, id);
    }

    /** Notes that somebody relies on these assets, so that no cleanup takes them for forgotten. */
    public void touch(Collection<StoredRow> assets) {
        if (!assets.isEmpty()) {
            jdbc.update("UPDATE assets SET updated_at = now() WHERE id = ANY (?)",
                    (Object) assets.stream().map(StoredRow::id).toArray(UUID[]::new));
        }
    }

    /** Those of the blobs that an asset has. */
    public Set<String> used(Collection<String> blobRefs) {
        return blobRefs.isEmpty() ? Set.of() : new HashSet<>(jdbc.queryForList(
                "SELECT blob_ref FROM assets WHERE blob_ref = ANY (?)",
                String.class, (Object) blobRefs.toArray(String[]::new)));
    }

    private boolean insert(NewRow row) {
        return jdbc.update("""
                INSERT INTO assets (repository_id, format, component_id, path, blob_ref, content_type, size,
                    checksum_md5, checksum_sha1, checksum_sha256, checksum_sha512, generated,
                    created_by, created_by_ip, last_modified, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now(), now())
                ON CONFLICT (repository_id, path) DO NOTHING
                """,
                row.repositoryId(), row.format(), row.componentId(), row.path(), row.blobRef(), row.contentType(),
                row.size(), row.checksums().get("md5"), row.checksums().get("sha1"),
                row.checksums().get("sha256"), row.checksums().get("sha512"),
                row.generated(), row.user(), row.ip()) == 1;
    }

    /**
     * Adds attributes to assets, and creates those that do not exist without content. Assets that
     * have the attributes already are not touched, and not waited for.
     *
     * @param attributes by path
     */
    void describe(
            UUID repositoryId, String format, String user, SortedMap<String, Map<String, Object>> attributes) {
        jdbc.update("""
                INSERT INTO assets (repository_id, format, path, attributes, created_by,
                    last_modified, created_at, updated_at)
                SELECT ?, ?, wanted.path, CAST(wanted.attributes AS jsonb), ?, now(), now(), now()
                FROM unnest(CAST(? AS text[]), CAST(? AS text[])) AS wanted (path, attributes)
                LEFT JOIN assets a ON a.repository_id = ? AND a.path = wanted.path
                WHERE a.id IS NULL OR NOT a.attributes @> CAST(wanted.attributes AS jsonb)
                ORDER BY wanted.path
                ON CONFLICT (repository_id, path) DO UPDATE
                SET attributes = assets.attributes || EXCLUDED.attributes, updated_at = now()
                """,
                repositoryId, format, user,
                attributes.keySet().toArray(String[]::new),
                attributes.values().stream().map(JSON::convertToDatabaseColumn).toArray(String[]::new),
                repositoryId);
    }

    /**
     * The component with these coordinates, created if there is none. It cannot be deleted before
     * the transaction ends.
     *
     * @param change what to do with its attributes, {@code null} for nothing
     */
    public UUID putComponent(
            UUID repositoryId,
            String format,
            ComponentCoordinates coordinates,
            UnaryOperator<Map<String, Object>> change) {
        while (true) {
            Optional<LockedComponent> existing = lockComponent(repositoryId, coordinates, change != null);
            if (existing.isPresent()) {
                if (change != null) {
                    jdbc.update("UPDATE components SET attributes = CAST(? AS jsonb), updated_at = now() WHERE id = ?",
                            JSON.convertToDatabaseColumn(change.apply(existing.get().attributes())),
                            existing.get().id());
                }
                return existing.get().id();
            }
            jdbc.update("""
                    INSERT INTO components (repository_id, format, namespace, name, version) VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """,
                    repositoryId, format, coordinates.namespace(), coordinates.name(), coordinates.version());
        }
    }

    private record LockedComponent(UUID id, Map<String, Object> attributes) {}

    private Optional<LockedComponent> lockComponent(
            UUID repositoryId, ComponentCoordinates coordinates, boolean toBeChanged) {
        boolean noNamespace = coordinates.namespace() == null;
        String select = "SELECT id, attributes FROM components WHERE repository_id = ? AND name = ? AND version = ?"
                // IS NOT DISTINCT FROM would cover both, and does not use the index.
                + (noNamespace ? " AND namespace IS NULL" : " AND namespace = ?")
                // Files of one version are often uploaded together. They wait for each other only
                // if they change the component.
                + (toBeChanged ? " FOR NO KEY UPDATE" : " FOR KEY SHARE");
        Object[] arguments = noNamespace
                ? new Object[] {repositoryId, coordinates.name(), coordinates.version()}
                : new Object[] {repositoryId, coordinates.name(), coordinates.version(), coordinates.namespace()};
        return jdbc.query(select,
                        (rs, number) -> new LockedComponent(
                                rs.getObject(1, UUID.class), JSON.convertToEntityAttribute(rs.getString(2))),
                        arguments)
                .stream().findFirst();
    }

    /** Deletes assets by a condition on the table {@code assets}, and returns how many there were. */
    public int delete(String condition, Object... arguments) {
        return jdbc.update("DELETE FROM assets WHERE " + condition, arguments);
    }

    /**
     * Deletes assets like {@link #delete}, and the components that have none left. Nobody could
     * download them, but every list and every search would still show them.
     */
    int deleteWithComponents(String condition, Object... arguments) {
        List<UUID> componentIds = jdbc.queryForList(
                "DELETE FROM assets WHERE " + condition + " RETURNING component_id", UUID.class, arguments);
        deleteEmptyComponents(componentIds);
        return componentIds.size();
    }

    /** Deletes those of the components that have no assets. The list may contain {@code null}. */
    int deleteEmptyComponents(Collection<UUID> componentIds) {
        UUID[] ids = componentIds.stream().filter(Objects::nonNull).distinct().sorted().toArray(UUID[]::new);
        if (ids.length == 0) {
            return 0;
        }
        // An upload that adds an asset to one of them holds a lock on it. Only a statement that
        // begins after that sees the asset.
        jdbc.queryForList("SELECT id FROM components WHERE id = ANY (?) ORDER BY id FOR UPDATE", UUID.class, (Object) ids);
        return jdbc.update("""
                DELETE FROM components c
                WHERE id = ANY (?) AND NOT EXISTS (SELECT FROM assets WHERE component_id = c.id)
                """, (Object) ids);
    }

    /**
     * Deletes a component whose assets do not name it, because the one it stands for is gone.
     *
     * @param path the asset it stands for. If there is one again, the component stays
     * @return whether it was deleted
     */
    public boolean deleteComponent(UUID repositoryId, ComponentCoordinates coordinates, String path) {
        return lockComponent(repositoryId, coordinates, false).map(LockedComponent::id).filter(id -> {
            jdbc.queryForList("SELECT id FROM components WHERE id = ? FOR UPDATE", UUID.class, id);
            return jdbc.update("""
                    DELETE FROM components
                    WHERE id = ? AND NOT EXISTS (SELECT FROM assets WHERE repository_id = ? AND path = ?)
                    """, id, repositoryId, path) > 0;
        }).isPresent();
    }

    /** Deletes a component together with its assets. */
    boolean deleteComponent(UUID componentId) {
        boolean exists = !jdbc.queryForList(
                "SELECT id FROM components WHERE id = ? FOR UPDATE", UUID.class, componentId).isEmpty();
        if (exists) {
            delete("component_id = ?", componentId);
            jdbc.update("DELETE FROM components WHERE id = ?", componentId);
        }
        return exists;
    }
}
