package de.bsnsoft.megarepo.core.security;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Carries one part of the authorization decision from the filter chain to the code that
 * stores an upload: the caller may publish, but not replace.
 *
 * <p>The chain knows who is asking, but not whether the file is there already; which file an
 * upload becomes is only known to the format, sometimes after reading the body. So the chain
 * leaves a note on the request, and {@code AssetStore} applies it in the transaction that
 * records the file: until its row is locked, another upload can still create it.
 */
public final class UploadPermission {

    private static final String REPLACING_DENIED = UploadPermission.class.getName() + ".REPLACING_DENIED";

    private UploadPermission() {}

    public static void denyReplacing(HttpServletRequest request) {
        request.setAttribute(REPLACING_DENIED, Boolean.TRUE);
    }

    /** The repository as this request may write to it. */
    public static RepositoryConfig apply(HttpServletRequest request, RepositoryConfig repo) {
        return request != null && Boolean.TRUE.equals(request.getAttribute(REPLACING_DENIED))
                ? repo.withoutReplacing()
                : repo;
    }
}
