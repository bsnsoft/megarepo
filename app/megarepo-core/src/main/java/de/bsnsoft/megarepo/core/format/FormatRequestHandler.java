package de.bsnsoft.megarepo.core.format;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import jakarta.servlet.http.HttpServletRequest;

import java.util.List;
import java.util.Optional;

public interface FormatRequestHandler {

    FormatResponse handleHostedGet(RepositoryConfig repo, String path, HttpServletRequest request);

    FormatResponse handleHostedPut(RepositoryConfig repo, String path, HttpServletRequest request);

    FormatResponse handleHostedDelete(RepositoryConfig repo, String path, HttpServletRequest request);

    FormatResponse handleProxyGet(RepositoryConfig repo, String path, HttpServletRequest request);

    FormatResponse handleGroupGet(RepositoryConfig repo, String path, HttpServletRequest request);

    boolean isMetadataPath(String path);

    /**
     * Whether a group answers this metadata path from the first member that has
     * it, instead of combining the documents of all members.
     *
     * <p>Members behind the one that answered are then not asked at all. That
     * keeps an unreachable proxy at the end of a group from delaying a package
     * that a hosted member already delivered, and it keeps the names of internal
     * packages from being looked up at a public registry.
     */
    default boolean isFirstHitMetadata(String path) {
        return false;
    }

    Optional<FormatResponse> mergeMetadata(RepositoryConfig groupRepo, String path, List<FormatResponse> memberResponses);

    /**
     * Whether a group answers this path by itself, with {@link #handleGroupGet}, because it is
     * about the client and the group and not about anything a member could have.
     */
    default boolean isAnsweredByGroup(String path) {
        return false;
    }

    /**
     * The words for a refusal that comes from a group and not from a member: nobody has the path,
     * members could not be asked, or there is nowhere to store an upload.
     *
     * @param general the refusal in the general form, which is also the default
     */
    default FormatResponse groupRefusal(String path, FormatResponse general) {
        return general;
    }
}
