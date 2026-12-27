package de.bsnsoft.megarepo.format.npm.publish;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.npm.registry.NpmDistTags;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import de.bsnsoft.megarepo.format.npm.registry.NpmManifest;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMaintenance;
import de.bsnsoft.megarepo.format.npm.scope.ScopedPackageResolver;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarball;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader;
import de.bsnsoft.megarepo.repository.firewall.FirewallUploadGate;
import de.bsnsoft.megarepo.repository.firewall.UploadBlockedException;
import de.bsnsoft.megarepo.repository.hosted.WritePolicyGuard;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class NpmPublishHandler {

    private static final Logger log = LoggerFactory.getLogger(NpmPublishHandler.class);
    private static final String FORMAT = "npm";

    private final BlobStoreManager blobStoreManager;
    private final ComponentJpaRepository componentRepository;
    private final AssetJpaRepository assetRepository;
    private final ScopedPackageResolver scopeResolver;
    private final NpmHostedPackages packages;
    private final NpmDistTags distTags;
    private final NpmPackageMaintenance maintenance;
    private final NpmTarballReader tarballReader;
    private final FirewallUploadGate firewall;
    private final ObjectMapper objectMapper;

    public NpmPublishHandler(
            BlobStoreManager blobStoreManager,
            ComponentJpaRepository componentRepository,
            AssetJpaRepository assetRepository,
            ScopedPackageResolver scopeResolver,
            NpmHostedPackages packages,
            NpmDistTags distTags,
            NpmPackageMaintenance maintenance,
            NpmTarballReader tarballReader,
            FirewallUploadGate firewall) {
        this.blobStoreManager = blobStoreManager;
        this.componentRepository = componentRepository;
        this.assetRepository = assetRepository;
        this.scopeResolver = scopeResolver;
        this.packages = packages;
        this.distTags = distTags;
        this.maintenance = maintenance;
        this.tarballReader = tarballReader;
        this.firewall = firewall;
        this.objectMapper = new ObjectMapper();
    }

    public FormatResponse handlePublish(
            RepositoryConfig repo, String packageName, HttpServletRequest request) {
        try {
            byte[] bodyBytes = request.getInputStream().readAllBytes();
            JsonNode root = objectMapper.readTree(bodyBytes);

            // Extract version info from versions object
            JsonNode versionsNode = root.get("versions");
            if (versionsNode == null || !versionsNode.isObject() || versionsNode.isEmpty()) {
                return new ErrorResponse(400, "Missing or empty 'versions' in publish payload");
            }

            // Extract attachments. Without one this is not a publish but a change to the
            // package document, which is how "npm deprecate" works.
            JsonNode attachmentsNode = root.get("_attachments");
            if (attachmentsNode == null || !attachmentsNode.isObject() || attachmentsNode.isEmpty()) {
                return maintenance.updateDocument(repo, packageName, root);
            }

            Map<String, String> requestedTags = new LinkedHashMap<>();
            root.path("dist-tags").properties()
                    .forEach(tag -> requestedTags.put(tag.getKey(), tag.getValue().asText()));
            for (String tag : requestedTags.keySet()) {
                if (!NpmDistTags.isValidName(tag)) {
                    return new ErrorResponse(400, "Invalid dist-tag: " + tag);
                }
            }
            for (var names = versionsNode.fieldNames(); names.hasNext(); ) {
                Optional<FormatResponse> refusal = refuseStore(repo, packageName, names.next());
                if (refusal.isPresent()) {
                    return refusal.get();
                }
            }
            versionsNode.fieldNames().forEachRemaining(version -> askFirewall(repo, packageName, version));
            List<Version> before = packages.versions(repo, packageName);
            Map<String, UUID> published = new LinkedHashMap<>();

            // Process each version
            Iterator<Map.Entry<String, JsonNode>> versionEntries = versionsNode.fields();
            while (versionEntries.hasNext()) {
                Map.Entry<String, JsonNode> versionEntry = versionEntries.next();
                String version = versionEntry.getKey();
                JsonNode versionMetadata = versionEntry.getValue();

                FormatResponse result = publishVersion(
                        repo, packageName, version, versionMetadata, attachmentsNode, request, published);
                if (!(result instanceof CreatedResponse)) {
                    return result;
                }
            }
            distTags.afterPublish(repo.id(), packageName, before, published,
                    requestedTags.isEmpty() ? null : requestedTags);

            return new CreatedResponse(packageName, Map.of());

        } catch (UploadBlockedException e) {
            throw e;
        } catch (IOException e) {
            log.error("Failed to read npm publish body for package={}: {}", packageName, e.getMessage());
            return new ErrorResponse(400, "Failed to read publish payload: " + e.getMessage());
        } catch (Exception e) {
            log.error("Failed to process npm publish for package={}: {}", packageName, e.getMessage());
            return new ErrorResponse(400, "Invalid publish payload: " + e.getMessage());
        }
    }

    private FormatResponse publishVersion(
            RepositoryConfig repo,
            String packageName,
            String version,
            JsonNode versionMetadata,
            JsonNode attachmentsNode,
            HttpServletRequest request,
            Map<String, UUID> published) {

        String namespace = null;
        String name = packageName;

        if (scopeResolver.isScoped(packageName)) {
            namespace = scopeResolver.getScope(packageName);
            name = scopeResolver.getPackageName(packageName);
        }

        // Build the expected tarball filename.
        // npm uses the convention: {scope-without-@}-{name}-{version}.tgz for scoped packages
        // e.g. @megarepo/test-pkg@1.0.0 -> megarepo-test-pkg-1.0.0.tgz
        // Also check for just {name}-{version}.tgz as a fallback.
        String tarballFilename = name + "-" + version + ".tgz";
        String scopedTarballFilename = null;
        if (namespace != null) {
            String scopeWithoutAt = namespace.startsWith("@") ? namespace.substring(1) : namespace;
            scopedTarballFilename = scopeWithoutAt + "-" + name + "-" + version + ".tgz";
        }

        // Find the attachment matching this version
        JsonNode attachment = attachmentsNode.get(tarballFilename);
        if (attachment == null && scopedTarballFilename != null) {
            attachment = attachmentsNode.get(scopedTarballFilename);
            if (attachment != null) {
                tarballFilename = scopedTarballFilename;
            }
        }
        if (attachment == null) {
            // Last resort: try the first attachment
            Iterator<String> fieldNames = attachmentsNode.fieldNames();
            if (fieldNames.hasNext()) {
                tarballFilename = fieldNames.next();
                attachment = attachmentsNode.get(tarballFilename);
            }
        }
        if (attachment == null) {
            return new ErrorResponse(400, "No attachment found for tarball: " + tarballFilename);
        }

        JsonNode dataNode = attachment.get("data");
        if (dataNode == null || !dataNode.isTextual()) {
            return new ErrorResponse(400, "Attachment missing 'data' field for: " + tarballFilename);
        }

        // Decode base64 tarball
        byte[] tarballData;
        try {
            tarballData = Base64.getDecoder().decode(dataNode.asText());
        } catch (IllegalArgumentException e) {
            return new ErrorResponse(400, "Invalid base64 data for attachment: " + tarballFilename);
        }

        return storeVersion(
                repo, packageName, version, versionMetadata, tarballData,
                request.getRemoteUser(), request.getRemoteAddr(), published);
    }

    /** Publishes a version from its tarball alone, as manual uploads (Web-UI / REST) do. */
    public FormatResponse publishTarball(
            RepositoryConfig repo,
            String packageName,
            String version,
            JsonNode packageJson,
            byte[] tarballData,
            String username,
            String clientIp) {
        Optional<FormatResponse> refusal = refuseStore(repo, packageName, version);
        if (refusal.isPresent()) {
            return refusal.get();
        }
        askFirewall(repo, packageName, version);
        List<Version> before = packages.versions(repo, packageName);
        Map<String, UUID> published = new LinkedHashMap<>();
        FormatResponse result = storeVersion(
                repo, packageName, version, packageJson, tarballData, username, clientIp, published);
        if (result instanceof CreatedResponse) {
            distTags.afterPublish(repo.id(), packageName, before, published, null);
        }
        return result;
    }

    /**
     * Stores a published npm package version from raw tarball bytes — the
     * shared core of both `npm publish` (base64 attachment) and manual
     * uploads (Web-UI / REST). Registry metadata needs no regeneration: it is
     * built dynamically from components/assets on every metadata GET.
     */
    private FormatResponse storeVersion(
            RepositoryConfig repo,
            String packageName,
            String version,
            JsonNode versionMetadata,
            byte[] tarballData,
            String username,
            String clientIp,
            Map<String, UUID> published) {

        String namespace = null;
        String name = packageName;

        if (scopeResolver.isScoped(packageName)) {
            namespace = scopeResolver.getScope(packageName);
            name = scopeResolver.getPackageName(packageName);
        }

        // Store the tarball blob
        BlobStore blobStore = blobStoreManager.get(repo.blobStoreName());
        Map<String, String> headers = Map.of("Content-Type", "application/gzip");
        BlobRef blobRef = blobStore.store(new ByteArrayInputStream(tarballData), tarballData.length, headers);

        Optional<Blob> storedBlob = blobStore.get(blobRef);
        if (storedBlob.isEmpty()) {
            return new ErrorResponse(500, "Failed to store tarball blob");
        }

        // Another publish of the same version may have finished in the meantime.
        Optional<FormatResponse> refusal = refuseStore(repo, packageName, version);
        if (refusal.isPresent()) {
            blobStore.delete(blobRef);
            return refusal.get();
        }

        // Create or update component
        ComponentEntity component = findOrCreateComponent(repo, namespace, name, version);

        // Store version metadata as component attributes
        Map<String, Object> attributes = new HashMap<>(component.getAttributes());
        if (versionMetadata.has("description")) {
            attributes.put("description", versionMetadata.get("description").asText());
        }
        if (versionMetadata.has("keywords") && versionMetadata.get("keywords").isArray()) {
            attributes.put("keywords", versionMetadata.get("keywords").toString());
        }
        if (versionMetadata.has("license")) {
            attributes.put("license", versionMetadata.get("license").asText());
        }
        attributes.remove(NpmManifest.ATTRIBUTE);
        attributes.remove(NpmManifest.ERROR_ATTRIBUTE);
        if (versionMetadata instanceof ObjectNode manifest) {
            attributes.put(NpmManifest.ATTRIBUTE, NpmManifest.prepare(manifest, readTarball(tarballData)));
            if (!manifest.path("deprecated").asText("").isEmpty()) {
                attributes.put(NpmManifest.DEPRECATED_ATTRIBUTE, manifest.get("deprecated").asText());
            }
        }
        component.setAttributes(attributes);
        component.setUpdatedAt(Instant.now());
        componentRepository.save(component);

        // Build the asset path
        String assetPath = NpmHostedPackages.tarballPath(namespace, name, version);

        // Create or update asset
        Instant now = Instant.now();
        try (Blob blob = storedBlob.get()) {
            AssetEntity asset = assetRepository
                    .findByRepositoryIdAndPath(repo.id(), assetPath)
                    .orElseGet(() -> {
                        var newAsset = new AssetEntity();
                        newAsset.setRepositoryId(repo.id());
                        newAsset.setPath(assetPath);
                        newAsset.setFormat(FORMAT);
                        newAsset.setCreatedAt(now);
                        return newAsset;
                    });

            asset.setComponentId(component.getId());
            asset.setBlobRef(blobRef.toExternalForm());
            asset.setContentType("application/gzip");
            asset.setSize(blob.properties().size());
            asset.setLastModified(now);
            asset.setUpdatedAt(now);
            asset.setCreatedBy(username);
            asset.setCreatedByIp(clientIp);

            Map<String, String> checksums = blob.properties().checksums();
            if (checksums != null) {
                asset.setChecksumMd5(checksums.get("md5"));
                asset.setChecksumSha1(checksums.get("sha1"));
                asset.setChecksumSha256(checksums.get("sha256"));
                asset.setChecksumSha512(checksums.get("sha512"));
            }

            assetRepository.save(asset);
        } catch (IOException e) {
            return new ErrorResponse(500, "Failed to process stored blob: " + e.getMessage());
        }

        published.put(version, component.getId());
        log.info("Published npm package {}@{} to repository {}", packageName, version, repo.name());
        return new CreatedResponse(assetPath, Map.of());
    }

    private Optional<FormatResponse> refuseStore(RepositoryConfig repo, String packageName, String version) {
        return WritePolicyGuard.refuseStore(repo, assetRepository.findByRepositoryIdAndPath(
                repo.id(), tarballPath(coordinates(packageName, version))));
    }

    /** Throws if the repository firewall refuses the version. */
    private void askFirewall(RepositoryConfig repo, String packageName, String version) {
        ComponentCoordinates coords = coordinates(packageName, version);
        firewall.check(repo, tarballPath(coords), coords, () -> null);
    }

    private ComponentCoordinates coordinates(String packageName, String version) {
        return new ComponentCoordinates(
                scopeResolver.isScoped(packageName) ? scopeResolver.getScope(packageName) : null,
                scopeResolver.getPackageName(packageName),
                version,
                Map.of());
    }

    private static String tarballPath(ComponentCoordinates coords) {
        return NpmHostedPackages.tarballPath(coords.namespace(), coords.name(), coords.version());
    }

    private ComponentEntity findOrCreateComponent(
            RepositoryConfig repo, String namespace, String name, String version) {
        return componentRepository
                .findByRepositoryIdAndNamespaceAndNameAndVersion(repo.id(), namespace, name, version)
                .orElseGet(() -> {
                    var component = new ComponentEntity();
                    component.setRepositoryId(repo.id());
                    component.setFormat(FORMAT);
                    component.setNamespace(namespace);
                    component.setName(name);
                    component.setVersion(version);

                    Instant now = Instant.now();
                    component.setCreatedAt(now);
                    component.setUpdatedAt(now);
                    return componentRepository.save(component);
                });
    }

    /** What the tarball says beyond the manifest, or {@code null} if it cannot be read. */
    private NpmTarball readTarball(byte[] tarballData) {
        try {
            return tarballReader.read(new ByteArrayInputStream(tarballData)).orElse(null);
        } catch (IOException e) {
            return null;
        }
    }
}
