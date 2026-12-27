package de.bsnsoft.megarepo.core.repository;

import java.util.Map;
import java.util.UUID;

/**
 * A repository, as the code that serves it sees it.
 *
 * @param replacingDenied whether the caller of the current request may publish here but not
 *     replace what is published, see {@link de.bsnsoft.megarepo.core.security.UploadPermission}
 * @param group the group the caller has addressed, if they are not to be told that this member of
 *     it has answered; otherwise {@code null}
 */
public record RepositoryConfig(
        UUID id,
        String name,
        String format,
        RepositoryType type,
        boolean online,
        String blobStoreName,
        Map<String, Object> attributes,
        boolean replacingDenied,
        String group
) {

    public RepositoryConfig(
            UUID id,
            String name,
            String format,
            RepositoryType type,
            boolean online,
            String blobStoreName,
            Map<String, Object> attributes) {
        this(id, name, format, type, online, blobStoreName, attributes, false, null);
    }

    public RepositoryConfig withoutReplacing() {
        return new RepositoryConfig(id, name, format, type, online, blobStoreName, attributes, true, group);
    }

    /** The same repository for a caller who is to see the name of this group instead. */
    public RepositoryConfig hiddenBehind(String group) {
        return new RepositoryConfig(
                id, name, format, type, online, blobStoreName, attributes, replacingDenied, group);
    }

    public boolean isHidden() {
        return group != null;
    }

    /** What to call it in an answer to the caller. The log gets {@link #name()}. */
    public String displayName() {
        return group != null ? group : name;
    }

    /** Whether uploads may be made here, and whether they may replace what is stored. */
    public WritePolicy writePolicy() {
        return WritePolicy.of(attributes);
    }
}
