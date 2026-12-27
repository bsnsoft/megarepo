package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.database.entity.PrivilegeEntity;

import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What one privilege allows for repositories.
 *
 * <p>There are two sources. The names Nexus gives its built-in privileges say everything by
 * themselves: {@code nx-repository-view-maven2-releases-read}. A row in {@code privileges}
 * describes any other name, by properties or by a pattern like
 * {@code nexus:repository-view:maven2:*:read,browse}.
 *
 * @param types view, admin or both
 * @param formats {@code null} for all
 * @param repositories {@code null} for all
 */
record Grant(
        Set<PrivilegeType> types, Set<String> formats, Set<String> repositories, Set<RepositoryAction> actions) {

    private static final String ALL = "*";
    private static final String WILDCARD_TYPE = "wildcard";
    private static final String WILDCARD_PREFIX = "nexus";

    /** The format has no hyphen, a repository may, so both ends are unambiguous. */
    private static final Pattern NAME =
            Pattern.compile("nx-(repository-view|repository-admin)-(\\*|[^-]+)-(.+)-(\\*|browse|read|edit|add|delete)");

    boolean covers(PrivilegeType type, RepositoryAction action, String format, String repository) {
        return covers(type, action)
                && (formats == null || (format != null && formats.contains(format)))
                && (repositories == null || repositories.contains(repository));
    }

    boolean covers(PrivilegeType type, RepositoryAction action) {
        return types.contains(type) && actions.contains(action);
    }

    /** Empty if the name is not one of those that describe themselves. */
    static Optional<Grant> fromName(String privilegeName) {
        Matcher name = NAME.matcher(privilegeName);
        return name.matches()
                ? Optional.of(new Grant(
                        types(name.group(1)), formats(name.group(2)), values(name.group(3)), actions(name.group(4))))
                : Optional.empty();
    }

    /** Empty if the privilege is about something else than repositories, like user administration. */
    static Optional<Grant> fromEntity(PrivilegeEntity privilege) {
        Map<String, Object> properties = privilege.getProperties();
        if (WILDCARD_TYPE.equals(privilege.getType())) {
            return fromPattern(text(properties.get("pattern")));
        }
        Set<PrivilegeType> types = types(privilege.getType());
        if (types.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Grant(
                types,
                formats(text(properties.get("format"))),
                values(text(properties.get("repository"))),
                actions(text(properties.get("actions")))));
    }

    /** {@code nexus:<type>:<format>:<repository>:<actions>}; what is left out at the end means all. */
    private static Optional<Grant> fromPattern(String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return Optional.empty();
        }
        String[] parts = pattern.trim().split(":");
        if (!ALL.equals(parts[0]) && !WILDCARD_PREFIX.equals(parts[0])) {
            return Optional.empty();
        }
        Set<PrivilegeType> types = types(part(parts, 1));
        return types.isEmpty()
                ? Optional.empty()
                : Optional.of(new Grant(
                        types, formats(part(parts, 2)), values(part(parts, 3)), actions(part(parts, 4))));
    }

    private static String part(String[] parts, int index) {
        return index < parts.length ? parts[index] : ALL;
    }

    private static Set<PrivilegeType> types(String value) {
        Set<String> names = values(value);
        return Arrays.stream(PrivilegeType.values())
                .filter(type -> names == null || names.contains(type.id()))
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(PrivilegeType.class)));
    }

    private static Set<RepositoryAction> actions(String value) {
        Set<String> names = values(value == null ? null : value.toLowerCase(Locale.ROOT));
        return names == null || names.contains("all")
                ? EnumSet.allOf(RepositoryAction.class)
                : Arrays.stream(RepositoryAction.values())
                        .filter(action -> names.contains(action.id()))
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(RepositoryAction.class)));
    }

    /** Maven repositories have the format {@code maven2}, as in Nexus. {@code maven} is what people write. */
    private static Set<String> formats(String value) {
        Set<String> names = values(value);
        return names == null
                ? null
                : names.stream().map(name -> "maven".equals(name) ? "maven2" : name).collect(Collectors.toSet());
    }

    /** The values of a comma-separated list, {@code null} for all of them. */
    private static Set<String> values(String list) {
        if (list == null) {
            return null;
        }
        List<String> values = Arrays.stream(list.split(",")).map(String::trim).toList();
        return values.contains(ALL) ? null : new HashSet<>(values);
    }

    private static String text(Object value) {
        return switch (value) {
            case null -> null;
            case Collection<?> values -> values.stream().map(String::valueOf).collect(Collectors.joining(","));
            default -> value.toString();
        };
    }
}
