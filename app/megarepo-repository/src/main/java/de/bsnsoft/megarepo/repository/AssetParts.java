package de.bsnsoft.megarepo.repository;

import java.util.List;
import java.util.UUID;

/**
 * For formats where one asset needs others: a Docker manifest is useless without its layers,
 * although nothing is wrong with the manifest itself.
 */
public interface AssetParts {

    /** The format as in {@code assets.format}. */
    String format();

    /**
     * @param blobRef the content of the asset, which exists
     * @return what the asset at this path needs and the repository does not have
     */
    List<String> missingParts(UUID repositoryId, String path, String blobRef);
}
