package de.bsnsoft.megarepo.rest.dto.repository;

import java.util.Map;

/**
 * @param upstreamOutage why this instance currently skips the upstream of a proxy repository,
 *     or {@code null} if it does not
 */
public record RepositoryXO(
        String name,
        String format,
        String type,
        String url,
        boolean online,
        String blobStoreName,
        Map<String, Object> attributes,
        long componentCount,
        long assetCount,
        long totalSize,
        String upstreamOutage,
        RepositoryPermissionsXO permissions) {}
