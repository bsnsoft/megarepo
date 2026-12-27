package de.bsnsoft.megarepo.repository.proxy;

import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * What the upstream makes of a path. {@code com/ac%6de/lib} and {@code com/acme/lib} are the same
 * to it, and it answers both with the same artifact. Whatever decides by a path what an artifact
 * is has to read it like that, or it takes a package that is blocked for one nobody has heard of.
 */
final class DecodedPath {

    private DecodedPath() {}

    static String of(String path) {
        try {
            return UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return path;
        }
    }
}
