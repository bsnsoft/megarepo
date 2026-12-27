package de.bsnsoft.megarepo.format.nuget.naming;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The one spelling of the paths that name a package.
 *
 * <p>Ids and versions are the same whatever their case, and {@code 1.0} is the same version as
 * {@code 1.0.0+build.7}. The clients of Microsoft normalize both before they ask for a package.
 * Others do not, and neither do people who write a URL by hand.
 */
public final class NugetPaths {

    private static final String FLAT_CONTAINER = "v3-flatcontainer/";
    private static final String REGISTRATIONS = "v3/registrations/";
    private static final String PACKAGE = "api/v2/package/";
    private static final String JSON = ".json";

    private NugetPaths() {}

    /** Paths that do not name a package are returned as they are. */
    public static String canonical(String requested) {
        // Some clients send a slash too many, and the handler does not mind.
        String path = requested.startsWith("/") ? requested.substring(1) : requested;
        if (path.startsWith(FLAT_CONTAINER)) {
            String[] names = names(path, FLAT_CONTAINER);
            if (names.length == 3) {
                return FLAT_CONTAINER + packageFile(names[0], names[1], names[2]);
            }
            return FLAT_CONTAINER + String.join("/", names);
        }
        if (path.startsWith(REGISTRATIONS)) {
            String[] names = names(path, REGISTRATIONS);
            if (names.length == 2 && names[1].endsWith(JSON) && !names[1].equals("index.json")) {
                names[1] = NugetNames.lowerVersion(withoutSuffix(names[1], JSON)) + JSON;
            }
            return REGISTRATIONS + String.join("/", names);
        }
        if (path.startsWith(PACKAGE)) {
            String[] names = names(path, PACKAGE);
            if (names.length == 2) {
                return PACKAGE + names[0] + "/" + NugetNames.lowerVersion(names[1]);
            }
        }
        return requested;
    }

    /** {@code {id}/{version}/{id}.{version}.nupkg}, or another file of that version. */
    private static String packageFile(String id, String version, String file) {
        String canonicalVersion = NugetNames.lowerVersion(version);
        String prefix = id + ".";
        // The version in the name of the package can be spelled in yet another way.
        if (file.startsWith(prefix) && file.endsWith(".nupkg")
                && canonicalVersion.equals(NugetNames.lowerVersion(
                        withoutSuffix(file.substring(prefix.length()), ".nupkg")))) {
            file = prefix + canonicalVersion + ".nupkg";
        }
        return id + "/" + canonicalVersion + "/" + file;
    }

    private static String withoutSuffix(String name, String suffix) {
        return name.substring(0, name.length() - suffix.length());
    }

    private static String[] names(String path, String prefix) {
        String names = path.substring(prefix.length()).toLowerCase(Locale.ROOT);
        return Stream.of(decoded(names).split("/")).filter(name -> !name.isEmpty()).toArray(String[]::new);
    }

    /** The router hands over what the client has sent, {@code %2b} for example. */
    private static String decoded(String names) {
        if (names.indexOf('%') < 0) {
            return names;
        }
        try {
            // A plus sign is a space only in a query.
            return URLDecoder.decode(names.replace("+", "%2B"), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return names;
        }
    }
}
