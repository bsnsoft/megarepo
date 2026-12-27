package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;

import java.util.Optional;

/** Whether an upload may take the place of a file the repository has. */
@FunctionalInterface
public interface ReplaceRule {

    /** What the write policy of the repository says, and whether the caller has the permission to edit. */
    ReplaceRule WRITE_POLICY = WritePolicyGuard::refuseReplacing;

    /** For files that change with every upload by design, such as Maven snapshots. */
    ReplaceRule ALWAYS = (repo, path) -> Optional.empty();

    /**
     * @param path the file that is there
     * @return the answer for the client if it has to stay
     */
    Optional<FormatResponse> refuse(RepositoryConfig repo, String path);
}
