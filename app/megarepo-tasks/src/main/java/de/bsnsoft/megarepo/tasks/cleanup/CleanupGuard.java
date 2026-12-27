package de.bsnsoft.megarepo.tasks.cleanup;

import de.bsnsoft.megarepo.database.entity.AssetEntity;

import java.util.List;

/**
 * For formats whose assets need each other. A cleanup policy looks at one asset at a time, so
 * it cannot tell that a file nobody has asked for in months is part of an image in daily use.
 * A format that implements this has the last word.
 */
public interface CleanupGuard {

    /** The format as in {@code assets.format}. */
    String format();

    /**
     * @param matching assets of one repository that a policy wants to delete, not
     *     necessarily all of them
     * @return those that can be deleted together without damaging anything that stays
     */
    List<AssetEntity> deletable(List<AssetEntity> matching);

    /**
     * Called when assets of one repository have been deleted, for what the format keeps about them
     * elsewhere.
     *
     * @param gone at least one
     */
    default void deleted(List<AssetEntity> gone) {}
}
