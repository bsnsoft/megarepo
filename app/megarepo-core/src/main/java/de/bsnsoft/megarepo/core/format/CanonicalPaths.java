package de.bsnsoft.megarepo.core.format;

/**
 * Implemented by the {@link FormatRequestHandler} of a format in which several paths name the same
 * file, as they do in NuGet, where {@code My.Package/1.0} is {@code my.package/1.0.0}.
 *
 * <p>The router asks for the one path under which the file is stored before it does anything else.
 * Everybody sees that path then: the handler that serves the file, the firewalls, which find out by
 * the path what is being downloaded, and the audit log.
 */
public interface CanonicalPaths {

    /** The path under which the file is stored; the same path if there is no other one. */
    String canonicalPath(String path);
}
