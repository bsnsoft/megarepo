package de.bsnsoft.megarepo.format.npm.registry;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.npm.scope.ScopedPackageResolver;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Finds the published versions of a package in a hosted npm repository. */
@Component
public class NpmHostedPackages {

    /** A published version and the tarball that goes with it. */
    public record Version(ComponentEntity component, AssetEntity tarball) {

        public String number() {
            return component.getVersion();
        }

        /** The deprecation message, or {@code null}. */
        public String deprecated() {
            return component.getAttributes().get(NpmManifest.DEPRECATED_ATTRIBUTE) instanceof String message
                            && !message.isEmpty()
                    ? message
                    : null;
        }
    }

    private final ComponentJpaRepository componentRepository;
    private final AssetJpaRepository assetRepository;
    private final ScopedPackageResolver scopeResolver;

    public NpmHostedPackages(
            ComponentJpaRepository componentRepository,
            AssetJpaRepository assetRepository,
            ScopedPackageResolver scopeResolver) {
        this.componentRepository = componentRepository;
        this.assetRepository = assetRepository;
        this.scopeResolver = scopeResolver;
    }

    /**
     * The versions of a package that can be installed, oldest first. A version whose tarball
     * is gone is left out: a client that picked it would fail on the download.
     */
    public List<Version> versions(RepositoryConfig repo, String packageName) {
        String namespace = scopeResolver.isScoped(packageName) ? scopeResolver.getScope(packageName) : null;
        String name = scopeResolver.getPackageName(packageName);

        List<ComponentEntity> components =
                componentRepository.findByRepositoryIdAndNamespaceAndName(repo.id(), namespace, name);
        if (components.isEmpty()) {
            return List.of();
        }
        List<String> paths = components.stream()
                .map(component -> tarballPath(namespace, name, component.getVersion()))
                .toList();
        Map<String, AssetEntity> tarballs = new HashMap<>();
        assetRepository.findByRepositoryIdAndPathIn(repo.id(), paths)
                .forEach(asset -> tarballs.put(asset.getPath(), asset));

        // Two components can exist for one version (no uniqueness without a scope); the tarball
        // says which of them counts.
        Map<String, Version> versions = new LinkedHashMap<>();
        components.stream().sorted(Comparator.comparing(ComponentEntity::getCreatedAt)).forEach(component -> {
            AssetEntity tarball = tarballs.get(tarballPath(namespace, name, component.getVersion()));
            if (tarball != null
                    && (!versions.containsKey(component.getVersion())
                            || component.getId().equals(tarball.getComponentId()))) {
                versions.put(component.getVersion(), new Version(component, tarball));
            }
        });
        return new ArrayList<>(versions.values());
    }

    /** Where the tarball of a version is stored, and served. */
    public static String tarballPath(String namespace, String name, String version) {
        String file = "-/" + name + "-" + version + ".tgz";
        return namespace != null ? namespace + "/" + name + "/" + file : file;
    }
}
