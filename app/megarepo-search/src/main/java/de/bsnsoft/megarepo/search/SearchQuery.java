package de.bsnsoft.megarepo.search;

import java.util.List;
import java.util.UUID;

/**
 * Immutable query parameters for searching components and assets.
 *
 * @param keyword            words that all have to match: name, namespace or version of a component, path of
 *                           an asset. Separated by blanks, {@code :} or {@code /}, so coordinates can be pasted
 * @param repositoryIds      only these repositories; {@code null} for all
 * @param format             filter by format (optional)
 * @param namespace          filter by exact groupId/scope (optional)
 * @param name               filter by exact name (optional)
 * @param version            filter by exact version (optional)
 * @param pageSize           page size, default 50, max 200
 * @param continuationToken  base64-encoded offset for pagination
 */
public record SearchQuery(
        String keyword,
        List<UUID> repositoryIds,
        String format,
        String namespace,
        String name,
        String version,
        int pageSize,
        String continuationToken) {

    public SearchQuery {
        if (pageSize <= 0) pageSize = 50;
        if (pageSize > 200) pageSize = 200;
    }
}
