package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.repository.ComponentAssetFinder;
import de.bsnsoft.megarepo.rest.dto.component.AssetXO;
import de.bsnsoft.megarepo.rest.dto.component.ComponentXO;
import org.springframework.stereotype.Component;

import java.util.List;

/** What the API returns for a component, the same in the component list and in the search. */
@Component
public class ComponentViews {

    private final ComponentAssetFinder componentAssetFinder;

    public ComponentViews(ComponentAssetFinder componentAssetFinder) {
        this.componentAssetFinder = componentAssetFinder;
    }

    ComponentXO inList(ComponentEntity component, RepositoryEntity repository) {
        return toXO(component, repository, componentAssetFinder.summary(component));
    }

    ComponentXO withAllAssets(ComponentEntity component, RepositoryEntity repository) {
        return toXO(component, repository, componentAssetFinder.all(component));
    }

    private static ComponentXO toXO(ComponentEntity component, RepositoryEntity repository, List<AssetEntity> assets) {
        return new ComponentXO(
                component.getId(),
                repository.getName(),
                component.getFormat(),
                component.getNamespace(),
                component.getName(),
                component.getVersion(),
                assets.stream().map(asset -> toXO(asset, repository)).toList());
    }

    private static AssetXO toXO(AssetEntity asset, RepositoryEntity repository) {
        return new AssetXO(
                asset.getId(),
                "/repository/" + repository.getName() + "/" + asset.getPath(),
                asset.getPath(),
                repository.getName(),
                asset.getFormat(),
                asset.getChecksumMd5(),
                asset.getChecksumSha1(),
                asset.getChecksumSha256(),
                asset.getChecksumSha512(),
                asset.getContentType(),
                asset.getLastModified(),
                asset.getLastDownloaded(),
                asset.getSize() != null ? asset.getSize() : 0L);
    }
}
