package de.bsnsoft.megarepo.format.nuget.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.nuget.meta.NupkgReader;
import de.bsnsoft.megarepo.format.nuget.meta.NuspecMetadata;
import de.bsnsoft.megarepo.format.nuget.naming.NugetNames;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.assets.StagedBlob;
import de.bsnsoft.megarepo.repository.assets.WritePolicyGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Handles {@code PUT /repository/{name}/api/v2/package} — the NuGet push
 * endpoint ({@code dotnet nuget push}). Despite the traditional V2 path this
 * is part of the V3 protocol (PackagePublish/2.0.0 resource).
 *
 * <p>The package is stored under the lowercase flat-container layout so that
 * subsequent restore requests hit the asset directly:
 * <pre>
 *   v3-flatcontainer/{id-lower}/{version-lower}/{id-lower}.{version-lower}.nupkg
 *   v3-flatcontainer/{id-lower}/{version-lower}/{id-lower}.nuspec
 * </pre>
 */
@Component
public class NugetPushHandler {

    private static final Logger log = LoggerFactory.getLogger(NugetPushHandler.class);

    private final AssetStore assetStore;
    private final ComponentJpaRepository components;
    private final NupkgReader nupkgReader;
    private final MultipartNupkgExtractor multipartExtractor;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NugetPushHandler(
            AssetStore assetStore,
            ComponentJpaRepository components,
            NupkgReader nupkgReader,
            MultipartNupkgExtractor multipartExtractor) {
        this.assetStore = assetStore;
        this.components = components;
        this.nupkgReader = nupkgReader;
        this.multipartExtractor = multipartExtractor;
    }

    public FormatResponse handlePush(RepositoryConfig repo, HttpServletRequest request) {
        try (InputStream nupkg = openPackage(request).orElse(null)) {
            if (nupkg == null) {
                return new ErrorResponse(400, "Push request contains no package file");
            }
            return storePackage(repo, BlobContent.of(nupkg), request.getRemoteUser(), request.getRemoteAddr());
        } catch (IOException e) {
            return unreadable(e);
        } catch (RuntimeException e) {
            // The blob stores wrap what goes wrong while they copy
            if (e.getCause() instanceof EOFException truncated) {
                return unreadable(truncated);
            }
            throw e;
        }
    }

    private static FormatResponse unreadable(IOException cause) {
        log.warn("Failed to read NuGet push payload: {}", cause.getMessage());
        return new ErrorResponse(400, "Push request contains no package file");
    }

    /**
     * Opens the package in the request. Multipart bodies may already have
     * been parsed by the container/framework (which consumes the raw input
     * stream), so the servlet Parts API is consulted first; if it is
     * unavailable for the method/container combination, the raw body is
     * parsed manually. Non-multipart bodies are taken verbatim.
     */
    private Optional<InputStream> openPackage(HttpServletRequest request) throws IOException {
        String contentType = request.getContentType();
        boolean multipart = contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/");

        if (multipart) {
            try {
                for (Part part : request.getParts()) {
                    if (part.getSize() > 0) {
                        return Optional.of(part.getInputStream());
                    }
                }
            } catch (Exception e) {
                log.debug("Servlet Parts API unavailable for NuGet push ({}), parsing body manually",
                        e.getMessage());
            }
        }
        return multipartExtractor.extract(contentType, request.getInputStream());
    }

    /**
     * Stores a {@code .nupkg} — the shared core of {@code dotnet nuget push}
     * and manual uploads (Web-UI / REST). Service index, flat-container
     * version list, registrations and search are generated dynamically from
     * components/assets, so no metadata regeneration is needed.
     *
     * <p>A version that exists is never replaced, whatever the write policy: NuGet clients
     * expect the conflict ({@code dotnet nuget push --skip-duplicate}).
     */
    public FormatResponse storePackage(
            RepositoryConfig repo, BlobContent nupkg, String username, String clientIp) {
        Optional<FormatResponse> refusal = WritePolicyGuard.refuseWrite(repo);
        if (refusal.isPresent()) {
            return refusal.get();
        }

        // Which package it is says the manifest inside, so the content comes first
        try (StagedBlob content = assetStore.receive(repo, "application/zip", nupkg)) {
            NupkgReader.NupkgContent manifest;
            try (InputStream stored = content.open()) {
                manifest = nupkgReader.read(stored);
            } catch (IOException e) {
                return new ErrorResponse(400, "Invalid NuGet package: " + e.getMessage());
            }
            return storePackage(repo, content, manifest, username, clientIp);
        }
    }

    private FormatResponse storePackage(
            RepositoryConfig repo,
            StagedBlob content,
            NupkgReader.NupkgContent manifest,
            String username,
            String clientIp) {
        NuspecMetadata metadata = manifest.metadata();
        String idLower = NugetNames.lowerId(metadata.id());
        String versionLower = NugetNames.lowerVersion(metadata.version());
        String version = nameOfVersion(repo, idLower, metadata.version());

        String basePath = "v3-flatcontainer/" + idLower + "/" + versionLower + "/";
        String nupkgPath = basePath + idLower + "." + versionLower + ".nupkg";
        String nuspecPath = basePath + idLower + ".nuspec";

        FormatResponse result = assetStore.store(new AssetUpload(repo, username, clientIp)
                .component(new ComponentCoordinates(null, idLower, version, Map.of()))
                .attributes(attributes -> withMetadata(attributes, metadata))
                .file(nupkgPath, content)
                .file(nuspecPath, "application/xml", BlobContent.of(manifest.nuspecBytes()))
                // NuGet semantics: re-pushing an existing version is a conflict
                .replace((repository, path) -> path.equals(nupkgPath)
                        ? Optional.of(new ErrorResponse(409, "Package %s %s already exists in repository %s"
                                .formatted(metadata.id(), version, repo.displayName())))
                        : Optional.empty()));
        if (result instanceof CreatedResponse) {
            log.info("Pushed NuGet package {} {} to repository {}", metadata.id(), version, repo.name());
        }
        return result;
    }

    /**
     * What the component of this version is called: as the author has written it, normalized. If
     * there is a component that only differs in case, it is the same version, and keeps its name.
     */
    private String nameOfVersion(RepositoryConfig repo, String idLower, String declared) {
        String version = NugetNames.normalizeVersion(declared);
        return components.findByRepositoryIdAndNamespaceAndName(repo.id(), null, idLower).stream()
                .map(ComponentEntity::getVersion)
                .filter(version::equalsIgnoreCase)
                .findFirst()
                .orElse(version);
    }

    private Map<String, Object> withMetadata(Map<String, Object> existing, NuspecMetadata metadata) {
        Map<String, Object> attributes = new HashMap<>(existing);
        attributes.put("originalId", metadata.id());
        attributes.put("originalVersion", metadata.version());
        if (metadata.description() != null) {
            attributes.put("description", metadata.description());
        }
        if (metadata.authors() != null) {
            attributes.put("authors", metadata.authors());
        }
        attributes.put("dependencies", dependenciesJson(metadata));
        return attributes;
    }

    private String dependenciesJson(NuspecMetadata metadata) {
        ArrayNode list = objectMapper.createArrayNode();
        for (NuspecMetadata.Dependency dependency : metadata.dependencies()) {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("id", dependency.id());
            node.put("range", dependency.versionRange() == null ? "" : dependency.versionRange());
            node.put("targetFramework", dependency.targetFramework() == null ? "" : dependency.targetFramework());
            list.add(node);
        }
        return list.toString();
    }
}
