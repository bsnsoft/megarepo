package de.bsnsoft.megarepo.core.security;

import java.util.Arrays;
import java.util.Locale;

/** The status of a user account. Stored and returned as {@link #name()}. */
public enum UserStatus {
    ACTIVE,
    LOCKED,
    DISABLED,
    CHANGE_PASSWORD;

    /**
     * Reads a status as clients write it: in any case, and with or without a separator,
     * since the Nexus API calls {@code CHANGE_PASSWORD} "changepassword".
     *
     * @throws IllegalArgumentException if there is no such status
     */
    public static UserStatus parse(String value) {
        String letters = value == null ? "" : value.replaceAll("[ _-]", "").toUpperCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(status -> status.name().replace("_", "").equals(letters))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown user status '" + value + "'. Use one of " + Arrays.toString(values())));
    }
}
