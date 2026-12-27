package de.bsnsoft.megarepo.core.repository;

import java.util.Map;
import java.util.UUID;

/**
 * A repository, as the code that serves it sees it.
 *
 * @param replacingDenied whether the caller of the current request may publish here but not
 *     replace what is published, see {@link de.bsnsoft.megarepo.core.security.UploadPermission}
 */
public record RepositoryConfig(
        UUID id,
        String name,
        String format,
        RepositoryType type,
        boolean online,
        String blobStoreName,
        Map<String, Object> attributes,
        boolean replacingDenied
) {

    public RepositoryConfig(
            UUID id,
            String name,
            String format,
            RepositoryType type,
            boolean online,
            String blobStoreName,
            Map<String, Object> attributes) {
        this(id, name, format, type, online, blobStoreName, attributes, false);
    }

    public RepositoryConfig withoutReplacing() {
        return new RepositoryConfig(id, name, format, type, online, blobStoreName, attributes, true);
    }

    /** Whether uploads may be made here, and whether they may replace what is stored. */
    public WritePolicy writePolicy() {
        return WritePolicy.of(attributes);
    }
}
