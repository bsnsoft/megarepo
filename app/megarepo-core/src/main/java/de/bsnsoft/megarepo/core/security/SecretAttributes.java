package de.bsnsoft.megarepo.core.security;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Keeps the credentials inside free-form attribute maps (repository attributes, blob store
 * configuration) out of everything that leaves the application.
 *
 * <p>Same convention as the outbound proxy and the LDAP servers: a secret is write-only.
 * Where {@code password} is stored, a reader sees {@code passwordSet: true} and nothing else.
 */
public final class SecretAttributes {

    private static final Set<String> SECRET_KEYS = Set.of("password", "secretaccesskey");
    private static final String MARKER_SUFFIX = "Set";

    private static final Pattern USER_INFO = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/?#]*@");

    private SecretAttributes() {}

    /**
     * Returns a deep copy without secrets. Each one is replaced by a boolean
     * {@code <key>Set} that says whether a value is stored; URLs lose their user info.
     */
    public static Map<String, Object> redact(Map<String, ?> attributes) {
        var result = new LinkedHashMap<String, Object>();
        attributes.forEach((key, value) -> {
            if (isSecret(key)) {
                result.put(key + MARKER_SUFFIX, isPresent(value));
            } else if (value instanceof String text && key.toLowerCase(Locale.ROOT).endsWith("url")) {
                result.put(key, withoutUserInfo(text));
            } else if (!isMarker(key)) {
                result.put(key, redactValue(value));
            }
        });
        return result;
    }

    /** Whether a non-empty secret is stored anywhere in the given attributes. */
    public static boolean containsSecret(Object attributes) {
        return switch (attributes) {
            case Map<?, ?> map -> map.entrySet().stream()
                    .anyMatch(entry -> isSecret(String.valueOf(entry.getKey()))
                            ? isPresent(entry.getValue())
                            : containsSecret(entry.getValue()));
            case List<?> list -> list.stream().anyMatch(SecretAttributes::containsSecret);
            case null, default -> false;
        };
    }

    /** Whether the key is one of the {@code <secret>Set} booleans {@link #redact} adds. */
    public static boolean isMarker(String key) {
        return key.endsWith(MARKER_SUFFIX) && isSecret(key.substring(0, key.length() - MARKER_SUFFIX.length()));
    }

    /**
     * Drops {@code user:password@} from a URL. Upstream fetches ignore that part (credentials
     * come from the repository's {@code proxy.username} and {@code proxy.password}), so it does
     * nothing except end up in responses, logs and audit entries.
     */
    public static String withoutUserInfo(String url) {
        return url == null ? null : USER_INFO.matcher(url).replaceFirst("$1");
    }

    private static Object redactValue(Object value) {
        return switch (value) {
            case Map<?, ?> map -> {
                var copy = new LinkedHashMap<String, Object>();
                map.forEach((key, nested) -> copy.put(String.valueOf(key), nested));
                yield redact(copy);
            }
            case List<?> list -> list.stream().map(SecretAttributes::redactValue).toList();
            case null, default -> value;
        };
    }

    private static boolean isSecret(String key) {
        return SECRET_KEYS.contains(key.toLowerCase(Locale.ROOT));
    }

    private static boolean isPresent(Object value) {
        return value != null && !(value instanceof String text && text.isEmpty());
    }
}
