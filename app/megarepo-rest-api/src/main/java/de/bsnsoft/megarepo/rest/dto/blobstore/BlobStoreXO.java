package de.bsnsoft.megarepo.rest.dto.blobstore;

import java.util.List;
import java.util.Map;

/**
 * @param availableSpaceInBytes free space on the disk; {@code null} for a store that is not a directory
 * @param capacityInBytes       size of that disk. Other stores and programs use it as well
 * @param repositories          the repositories that keep their files here
 */
public record BlobStoreXO(
        String name,
        String type,
        long blobCount,
        long totalSizeInBytes,
        Long availableSpaceInBytes,
        Long capacityInBytes,
        List<String> repositories,
        Map<String, Object> config) {}
