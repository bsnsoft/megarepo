package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.WritePolicy;

import java.util.Optional;

/**
 * Applies the {@link WritePolicy} of a hosted repository, and the permission of the caller to
 * replace something ({@link RepositoryConfig#replacingDenied()}).
 *
 * <p>{@link AssetStore} asks for every upload. Formats ask themselves only for changes that store
 * no file, npm dist-tags for example.
 *
 * <p>Status and wording are those of Nexus, because clients recognize them: {@code twine upload
 * --skip-existing} looks for "updating asset" in a 400.
 */
public final class WritePolicyGuard {

    private WritePolicyGuard() {}

    /** The refusal if the repository takes no uploads at all. */
    public static Optional<FormatResponse> refuseWrite(RepositoryConfig repo) {
        return repo.writePolicy() == WritePolicy.DENY
                ? Optional.of(refusal("Repository is read only: " + repo.displayName()))
                : Optional.empty();
    }

    /**
     * The refusal if a file that is there must not be replaced: never in this repository, or not by
     * this caller.
     */
    static Optional<FormatResponse> refuseReplacing(RepositoryConfig repo, String path) {
        if (repo.writePolicy() == WritePolicy.ALLOW_ONCE) {
            return Optional.of(refusal("Repository does not allow updating assets: " + repo.displayName()
                    + " (" + path + " already exists)"));
        }
        return repo.replacingDenied()
                ? Optional.of(replacingDenied(repo, path + " already exists"))
                : Optional.empty();
    }

    /**
     * The refusal if something published may not be changed, although no file is replaced: an
     * npm dist-tag, a deprecation. {@link WritePolicy#ALLOW_ONCE} allows that.
     *
     * @param what the thing that would change, for the message
     */
    public static Optional<FormatResponse> refuseChange(RepositoryConfig repo, String what) {
        Optional<FormatResponse> refusal = refuseWrite(repo);
        return refusal.isEmpty() && repo.replacingDenied()
                ? Optional.of(replacingDenied(repo, what))
                : refusal;
    }

    /** What a caller is told who may publish in a repository, but not replace anything there. */
    public static String replacingDeniedMessage(RepositoryConfig repo, String reason) {
        return "Replacing what is published in '%s' needs the permission 'edit' (%s)".formatted(repo.displayName(), reason);
    }

    private static FormatResponse replacingDenied(RepositoryConfig repo, String reason) {
        return ErrorResponseWithHeaders.refusal(403, "Forbidden", replacingDeniedMessage(repo, reason));
    }

    private static FormatResponse refusal(String message) {
        return ErrorResponseWithHeaders.refusal(400, "Bad Request", message);
    }
}
