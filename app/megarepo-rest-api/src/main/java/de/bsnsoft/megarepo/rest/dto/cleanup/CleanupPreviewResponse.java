package de.bsnsoft.megarepo.rest.dto.cleanup;

import de.bsnsoft.megarepo.rest.dto.component.AssetXO;

import java.util.List;

/**
 * @param assetsToDelete the first of them
 * @param totalSize      of all
 * @param count          all of them
 */
public record CleanupPreviewResponse(List<AssetXO> assetsToDelete, long totalSize, int count) {}
