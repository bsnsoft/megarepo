package de.bsnsoft.megarepo.core.network;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The forward proxy all outgoing HTTP connections go through, unless their target is on the
 * list of exceptions.
 *
 * @param username      {@code null} if the proxy wants no login
 * @param nonProxyHosts hosts that are contacted directly. {@code *} stands for anything, and
 *                      {@code .example.com} means every host below that domain
 */
public record OutboundProxy(String host, int port, String username, String password, List<String> nonProxyHosts) {

    public OutboundProxy {
        nonProxyHosts = nonProxyHosts == null ? List.of() : List.copyOf(nonProxyHosts);
    }

    public boolean hasLogin() {
        return username != null && !username.isBlank() && password != null && !password.isBlank();
    }

    /** Whether a target is contacted directly. */
    public boolean isBypassedFor(String targetHost) {
        return targetHost != null
                && nonProxyHosts.stream()
                        .map(String::trim)
                        .filter(pattern -> !pattern.isEmpty())
                        .anyMatch(pattern -> matches(pattern, targetHost));
    }

    private static boolean matches(String pattern, String host) {
        String glob = pattern.startsWith(".") ? "*" + pattern : pattern;
        StringBuilder regex = new StringBuilder();
        for (String literal : glob.split("\\*", -1)) {
            regex.append(regex.isEmpty() ? "" : ".*").append(Pattern.quote(literal));
        }
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE).matcher(host).matches();
    }

    /** Without the password. */
    @Override
    public String toString() {
        return "OutboundProxy[%s:%d]".formatted(host, port);
    }
}
