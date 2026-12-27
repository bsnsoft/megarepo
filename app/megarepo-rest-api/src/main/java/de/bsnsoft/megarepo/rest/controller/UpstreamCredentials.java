package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.security.SecretAttributes;

import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The write side of the credentials in a proxy repository's attributes. Responses never
 * contain a password (see {@link SecretAttributes#redact}), so an update that comes back
 * without one must not delete it.
 *
 * <p>Credentials live in up to three places: {@code proxy.username}/{@code proxy.password},
 * the older {@code proxy.authentication} block, and {@code proxy.httpProxy} for the HTTP
 * proxy in between. For each of them:
 * <ul>
 *   <li>a missing or empty password, or {@link #PLACEHOLDER}, keeps the stored one;</li>
 *   <li>a missing {@code username} keeps the stored one as well;</li>
 *   <li>an empty {@code username} removes user name and password.</li>
 * </ul>
 * Leaving out the whole {@code httpProxy} block still means "no HTTP proxy".
 *
 * <p>A stored password is only kept while it goes to the server it was entered for. Every
 * signed-in account may update a repository; without this check it could point the
 * repository at a server of its own and have the password delivered there.
 */
final class UpstreamCredentials {

    /** What a client may send instead of a password it was not told. Never stored. */
    static final String PLACEHOLDER = "********";

    private static final String USERNAME = "username";
    private static final String PASSWORD = "password";
    private static final String AUTHENTICATION = "authentication";
    private static final String HTTP_PROXY = "httpProxy";

    private UpstreamCredentials() {}

    /** Prepares the attributes of a new repository for storage. */
    static Map<String, Object> clean(Map<String, Object> requested) {
        var result = new HashMap<String, Object>();
        requested.forEach((key, value) -> {
            if (SecretAttributes.isMarker(key) || (PASSWORD.equals(key) && PLACEHOLDER.equals(value))) {
                return;
            }
            Map<String, Object> nested = asMap(value);
            result.put(key, nested != null ? clean(nested) : value);
        });
        return result;
    }

    /**
     * Prepares the attributes of an updated repository for storage, carrying over the
     * stored passwords the request leaves unchanged.
     *
     * @throws ValidationException if a password would be kept although the address it is
     *     sent to has changed
     */
    static Map<String, Object> merge(Map<String, Object> stored, Map<String, Object> requested) {
        Map<String, Object> result = clean(requested);
        Map<String, Object> storedProxy = asMap(stored.get("proxy"));
        Map<String, Object> proxy = asMap(result.get("proxy"));
        if (storedProxy == null || proxy == null) {
            return result;
        }

        // Naming credentials in one form replaces the other form.
        boolean flatForm = proxy.containsKey(USERNAME);
        boolean blockForm = proxy.containsKey(AUTHENTICATION);
        boolean kept = keepPassword(storedProxy, proxy, !blockForm);
        Map<String, Object> storedAuthentication = asMap(storedProxy.get(AUTHENTICATION));
        if (storedAuthentication != null) {
            if (!flatForm && !blockForm) {
                proxy.put(AUTHENTICATION, new HashMap<>());
            }
            Map<String, Object> authentication = asMap(proxy.get(AUTHENTICATION));
            if (authentication != null) {
                kept |= keepPassword(storedAuthentication, authentication, true);
            }
        }
        if (kept && upstreamMoved(storedProxy, proxy)) {
            throw new ValidationException("The address of the upstream or of its HTTP proxy has changed. Enter the "
                    + "upstream password again, or send an empty 'username' to remove the stored credentials.");
        }

        Map<String, Object> storedHttpProxy = asMap(storedProxy.get(HTTP_PROXY));
        Map<String, Object> httpProxy = asMap(proxy.get(HTTP_PROXY));
        if (storedHttpProxy != null
                && httpProxy != null
                && keepPassword(storedHttpProxy, httpProxy, true)
                && !sameHttpProxy(storedHttpProxy, httpProxy)) {
            throw new ValidationException("The address of the HTTP proxy has changed. Enter the password for "
                    + "'proxy.httpProxy' again, or send an empty 'username' to remove the stored credentials.");
        }
        return result;
    }

    /**
     * Applies the rules above to one block.
     *
     * @param restoreUsername whether a missing {@code username} means "unchanged"
     * @return whether a non-empty stored password was carried over
     */
    private static boolean keepPassword(
            Map<String, Object> stored, Map<String, Object> block, boolean restoreUsername) {
        if (!block.containsKey(USERNAME) && restoreUsername && stored.containsKey(USERNAME)) {
            block.put(USERNAME, stored.get(USERNAME));
        }
        if (isBlank(block.get(USERNAME))) {
            block.remove(USERNAME);
            block.remove(PASSWORD);
            return false;
        }
        if (!isBlank(block.get(PASSWORD)) || !stored.containsKey(PASSWORD)) {
            return false;
        }
        block.put(PASSWORD, stored.get(PASSWORD));
        return !isBlank(stored.get(PASSWORD));
    }

    /**
     * Whether the upstream password would now reach another server: a different upstream, or
     * a different HTTP proxy, which reads the header of every plain {@code http://} request.
     */
    private static boolean upstreamMoved(Map<String, Object> storedProxy, Map<String, Object> proxy) {
        if (!Objects.equals(origin(storedProxy.get("remoteUrl")), origin(proxy.get("remoteUrl")))) {
            return true;
        }
        Map<String, Object> httpProxy = asMap(proxy.get(HTTP_PROXY));
        if (httpProxy == null || isBlank(httpProxy.get("host"))) {
            return false;
        }
        Map<String, Object> storedHttpProxy = asMap(storedProxy.get(HTTP_PROXY));
        return storedHttpProxy == null || !sameHttpProxy(storedHttpProxy, httpProxy);
    }

    private static boolean sameHttpProxy(Map<String, Object> stored, Map<String, Object> requested) {
        return text(stored.get("host")).equalsIgnoreCase(text(requested.get("host")))
                && text(stored.get("port")).equals(text(requested.get("port")));
    }

    /** Scheme, host and port of a URL, with the default port filled in. */
    private static String origin(Object url) {
        try {
            URI uri = URI.create(text(url));
            String scheme = text(uri.getScheme()).toLowerCase(Locale.ROOT);
            String host = text(uri.getHost()).toLowerCase(Locale.ROOT);
            int port = uri.getPort() != -1 ? uri.getPort() : "https".equals(scheme) ? 443 : 80;
            return scheme + "://" + host + ":" + port;
        } catch (IllegalArgumentException e) {
            return text(url);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private static boolean isBlank(Object value) {
        return value == null || (value instanceof String text && text.isBlank());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }
}
