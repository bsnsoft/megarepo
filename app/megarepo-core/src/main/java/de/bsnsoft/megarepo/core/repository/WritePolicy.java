package de.bsnsoft.megarepo.core.repository;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * What a hosted repository does with an upload.
 *
 * <p>The setting lives in the repository attributes as {@code storage.writePolicy}, the place
 * Nexus uses. The flat form {@code writePolicy} is accepted as input and moved there when a
 * repository is created or updated.
 */
public enum WritePolicy {

    /** Uploads are accepted and may replace what is already stored. */
    ALLOW,

    /** Uploads are accepted, but a stored artifact is never replaced. */
    ALLOW_ONCE,

    /** Uploads are refused. */
    DENY;

    private static final String STORAGE = "storage";
    private static final String WRITE_POLICY = "writePolicy";

    /** Reads a policy name; case does not matter, because Nexus writes it in lower case. */
    public static Optional<WritePolicy> parse(Object value) {
        if (value instanceof String name) {
            for (WritePolicy policy : values()) {
                if (policy.name().equalsIgnoreCase(name.trim())) {
                    return Optional.of(policy);
                }
            }
        }
        return Optional.empty();
    }

    /** The raw value stored in {@code storage.writePolicy}, or {@code null}. */
    public static Object nestedValue(Map<String, Object> attributes) {
        return attributes != null && attributes.get(STORAGE) instanceof Map<?, ?> storage
                ? storage.get(WRITE_POLICY)
                : null;
    }

    /** The raw value given in the flat form {@code writePolicy}, or {@code null}. */
    public static Object flatValue(Map<String, Object> attributes) {
        return attributes != null ? attributes.get(WRITE_POLICY) : null;
    }

    /**
     * The policy a repository is subject to.
     *
     * <p>Without a readable value that is {@link #ALLOW}: a repository must not start refusing
     * uploads because nobody decided anything. New repositories get their default written into
     * the attributes instead, see {@link #defaultFor}.
     */
    public static WritePolicy of(Map<String, Object> attributes) {
        return parse(nestedValue(attributes)).orElse(ALLOW);
    }

    /**
     * The policy a newly created hosted repository gets when the request names none.
     *
     * <p>Package formats publish releases, and a release must not change once somebody has
     * resolved it. Maven repositories that only take snapshots, raw files and Docker tags are
     * replaced as a matter of course.
     */
    public static WritePolicy defaultFor(String format, Map<String, Object> attributes) {
        return switch (format == null ? "" : format.toLowerCase(Locale.ROOT)) {
            case "maven2" -> isSnapshotOnly(attributes) ? ALLOW : ALLOW_ONCE;
            case "npm", "pypi", "nuget" -> ALLOW_ONCE;
            default -> ALLOW;
        };
    }

    /** A copy of the attributes with this policy as {@code storage.writePolicy}. */
    public Map<String, Object> storeIn(Map<String, Object> attributes) {
        Map<String, Object> result = new HashMap<>(attributes);
        result.remove(WRITE_POLICY);
        Map<String, Object> storage = new HashMap<>();
        if (attributes.get(STORAGE) instanceof Map<?, ?> existing) {
            existing.forEach((key, value) -> storage.put(String.valueOf(key), value));
        }
        storage.put(WRITE_POLICY, name());
        result.put(STORAGE, storage);
        return result;
    }

    private static boolean isSnapshotOnly(Map<String, Object> attributes) {
        return attributes != null
                && attributes.get("maven") instanceof Map<?, ?> maven
                && maven.get("versionPolicy") instanceof String versionPolicy
                && "SNAPSHOT".equalsIgnoreCase(versionPolicy);
    }
}
