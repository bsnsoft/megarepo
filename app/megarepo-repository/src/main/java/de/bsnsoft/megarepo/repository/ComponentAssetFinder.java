package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The assets of a component, whichever way its format connects the two. */
@Component
public class ComponentAssetFinder {

    private static final PageRequest LIMIT = PageRequest.of(0, 100);

    private final AssetJpaRepository assetJpaRepository;
    private final Map<String, ComponentAssets> byFormat;

    @Autowired
    public ComponentAssetFinder(AssetJpaRepository assetJpaRepository, ObjectProvider<ComponentAssets> formats) {
        this(assetJpaRepository, formats.stream().toList());
    }

    public ComponentAssetFinder(AssetJpaRepository assetJpaRepository, List<ComponentAssets> formats) {
        this.assetJpaRepository = assetJpaRepository;
        this.byFormat = formats.stream().collect(Collectors.toMap(ComponentAssets::format, Function.identity()));
    }

    /** Enough for a list: one query, and for an image its tag only. */
    public List<AssetEntity> summary(ComponentEntity component) {
        return byFormat.containsKey(component.getFormat())
                ? unlinkedMainAsset(component).stream().toList()
                : assetJpaRepository.findByComponentId(component.getId(), LIMIT).getContent();
    }

    /** See {@link ComponentAssets#mainAsset}; empty for formats whose assets name their component. */
    public Optional<AssetEntity> unlinkedMainAsset(ComponentEntity component) {
        ComponentAssets format = byFormat.get(component.getFormat());
        return format == null ? Optional.empty() : format.mainAsset(component);
    }

    /** Everything the component consists of, for an image with its layers. */
    public List<AssetEntity> all(ComponentEntity component) {
        ComponentAssets format = byFormat.get(component.getFormat());
        return format == null ? summary(component) : format.allAssets(component);
    }
}
