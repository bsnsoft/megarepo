package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;

import java.util.List;
import java.util.Optional;

/**
 * For formats that do not link their assets to the component they belong to. A Docker layer
 * belongs to every image that uses it, so no asset of an image has a component.
 */
public interface ComponentAssets {

    /** The format as in {@code components.format}. */
    String format();

    /** The asset without which the component does not exist for clients, such as the tag of an image. */
    Optional<AssetEntity> mainAsset(ComponentEntity component);

    /**
     * Everything a client downloads with the component, the main asset first. May read the
     * content of the main asset, so this is for one component and not for lists.
     */
    List<AssetEntity> allAssets(ComponentEntity component);

    /**
     * Deletes the component if its {@link #mainAsset} does not exist, and does not begin to exist at
     * the same moment.
     *
     * @return whether it was deleted
     */
    boolean deleteIfGone(ComponentEntity component);
}
