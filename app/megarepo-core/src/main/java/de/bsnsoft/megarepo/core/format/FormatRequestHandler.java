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
     * What a routing rule is asked about when a proxy gets this request: the path in the one
     * spelling the format has for it. Many formats accept several, such as {@code Foo_Bar} for
     * {@code foo-bar}, and a rule must not depend on which one a client uses.
     *
     * @return {@code null} if the upstream is never asked for this path, so that no rule applies
     */
    default String routingPath(String path) {
        return path;
    }

    /**
     * Whether a group answers this path by itself, with {@link #handleGroupGet}, because it is
     * about the client and the group and not about anything a member could have.
     */
    default boolean isAnsweredByGroup(String path) {
        return false;
    }

    /**
     * Whether a client may be asking whether this is there because it is about to upload it. Then a
     * group does not insist on an answer from every member: that a proxy cannot reach its upstream
     * is no reason to refuse an upload.
     */
    default boolean asksBeforeUpload(String path, HttpServletRequest request) {
        return false;
    }

    /**
     * Whether a client gets along without this and only fails if it is told that nobody knows. Then
     * a proxy that cannot reach its upstream says that it does not have it, and so does a group.
     */
    default boolean isDispensable(String path) {
        return false;
    }

    /**
     * The words for a refusal that no repository has made: no member of a group has the path or
     * can store an upload, members could not be asked, or a routing rule keeps the path back.
     *
     * @param general the refusal in the general form, which is also the default
     */
    default FormatResponse refusal(String path, FormatResponse general) {
        return general;
    }
}
