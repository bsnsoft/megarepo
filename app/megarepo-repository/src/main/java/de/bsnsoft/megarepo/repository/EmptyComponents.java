package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Components without a single file. Lists and searches show them, and nobody can download them.
 *
 * <p>Until 0.12.0 a component stayed when its last file was deleted. Now the two go together, so
 * no new ones come up, and what is left from earlier can be deleted here.
 */
@Service
public class EmptyComponents {

    private static final int BATCH = 500;
    private static final UUID START = new UUID(0, 0);

    private final JdbcTemplate jdbc;
    private final AssetStore assetStore;
    /** Formats whose assets do not name their component: a component of these always looks empty in the table. */
    private final Map<String, ComponentAssets> unlinkedFormats;

    @Autowired
    public EmptyComponents(JdbcTemplate jdbc, AssetStore assetStore, ObjectProvider<ComponentAssets> formats) {
        this(jdbc, assetStore, formats.stream().toList());
    }

    EmptyComponents(JdbcTemplate jdbc, AssetStore assetStore, List<ComponentAssets> formats) {
        this.jdbc = jdbc;
        this.assetStore = assetStore;
        this.unlinkedFormats = formats.stream().collect(Collectors.toMap(ComponentAssets::format, Function.identity()));
    }

    public record EmptyComponent(
            String repository, String format, String namespace, String name, String version, Instant createdAt) {}

    /**
     * @param count    how many there are
     * @param examples the first of them
     */
    public record Found(long count, List<EmptyComponent> examples) {}

    private record Row(ComponentEntity component, EmptyComponent description) {}

    private static final RowMapper<Row> ROW = (rs, number) -> {
        var component = new ComponentEntity();
        component.setId(rs.getObject("id", UUID.class));
        component.setRepositoryId(rs.getObject("repository_id", UUID.class));
        component.setFormat(rs.getString("format"));
        component.setNamespace(rs.getString("namespace"));
        component.setName(rs.getString("name"));
        component.setVersion(rs.getString("version"));
        return new Row(component, new EmptyComponent(
                rs.getString("repository"), component.getFormat(), component.getNamespace(), component.getName(),
                component.getVersion(), rs.getTimestamp("created_at").toInstant()));
    };

    public Found find(int examples) {
        var found = new ArrayList<EmptyComponent>();
        long[] count = {0};
        forEachBatch(empty -> {
            count[0] += empty.size();
            empty.stream().limit(examples - found.size()).map(Row::description).forEach(found::add);
        });
        return new Found(count[0], List.copyOf(found));
    }

    /**
     * Deletes them. If somebody publishes a file for one of them at the same moment, it stays.
     *
     * @return how many there were
     */
    public long delete() {
        long[] deleted = {0};
        forEachBatch(empty -> {
            Map<Boolean, List<ComponentEntity>> byKind = empty.stream().map(Row::component)
                    .collect(Collectors.partitioningBy(component -> unlinkedFormats.containsKey(component.getFormat())));
            deleted[0] += assetStore.deleteEmptyComponents(
                    byKind.get(false).stream().map(ComponentEntity::getId).toList());
            for (ComponentEntity component : byKind.get(true)) {
                deleted[0] += unlinkedFormats.get(component.getFormat()).deleteIfGone(component) ? 1 : 0;
            }
        });
        return deleted[0];
    }

    /** Goes by the id, so that it does not matter whether those it has found are deleted meanwhile. */
    private void forEachBatch(Consumer<List<Row>> action) {
        UUID position = START;
        while (true) {
            List<Row> batch = jdbc.query("""
                    SELECT c.id, c.repository_id, c.format, c.namespace, c.name, c.version, c.created_at, r.name AS repository
                    FROM components c JOIN repositories r ON r.id = c.repository_id
                    WHERE c.id > ? AND NOT EXISTS (SELECT FROM assets a WHERE a.component_id = c.id)
                    ORDER BY c.id LIMIT ?
                    """, ROW, position, BATCH);
            if (batch.isEmpty()) {
                return;
            }
            position = batch.getLast().component().getId();
            action.accept(batch.stream().filter(this::isEmpty).toList());
        }
    }

    private boolean isEmpty(Row row) {
        ComponentAssets format = unlinkedFormats.get(row.component().getFormat());
        return format == null || format.mainAsset(row.component()).isEmpty();
    }
}
