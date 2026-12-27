package de.bsnsoft.megarepo.format.npm.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import de.bsnsoft.megarepo.repository.AssetService;
import de.bsnsoft.megarepo.repository.ComponentService;
import de.bsnsoft.megarepo.repository.hosted.WritePolicyGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Changes to a hosted package that publish nothing: {@code npm dist-tag}, {@code npm deprecate}
 * and {@code npm unpublish}.
 *
 * <p>Tags and deprecations can be changed in a repository that never replaces a published version,
 * but not in a read-only one. Deleting is no matter of the write policy, here as in every format.
 */
@Component
public class NpmPackageMaintenance {

    private static final Logger log = LoggerFactory.getLogger(NpmPackageMaintenance.class);

    private final NpmHostedPackages packages;
    private final NpmDistTags distTags;
    private final ComponentJpaRepository componentRepository;
    private final AssetJpaRepository assetRepository;
    private final ComponentService componentService;
    private final AssetService assetService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NpmPackageMaintenance(
            NpmHostedPackages packages,
            NpmDistTags distTags,
            ComponentJpaRepository componentRepository,
            AssetJpaRepository assetRepository,
            ComponentService componentService,
            AssetService assetService) {
        this.packages = packages;
        this.distTags = distTags;
        this.componentRepository = componentRepository;
        this.assetRepository = assetRepository;
        this.componentService = componentService;
        this.assetService = assetService;
    }

    /** {@code GET -/package/{name}/dist-tags} */
    public FormatResponse listDistTags(RepositoryConfig repo, String packageName) {
        List<Version> versions = packages.versions(repo, packageName);
        return versions.isEmpty()
                ? notFound(packageName)
                : json(distTags.of(repo.id(), packageName, versions));
    }

    /** {@code PUT -/package/{name}/dist-tags/{tag}} with the version as a JSON string. */
    public FormatResponse setDistTag(
            RepositoryConfig repo, String packageName, String tag, HttpServletRequest request) {
        Optional<FormatResponse> refusal = WritePolicyGuard.refuseChange(repo, "dist-tag " + tag);
        if (refusal.isPresent()) {
            return refusal.get();
        }
        String number;
        try {
            number = objectMapper.readTree(request.getInputStream()).asText("");
        } catch (IOException e) {
            return error(400, "The request body must be a version as a JSON string");
        }
        if (!NpmDistTags.isValidName(tag)) {
            return error(400, "Invalid dist-tag: " + tag);
        }
        Optional<Version> version = packages.versions(repo, packageName).stream()
                .filter(candidate -> candidate.number().equals(number))
                .findFirst();
        if (version.isEmpty()) {
            return error(404, "Version not found: " + packageName + "@" + number);
        }
        distTags.point(repo.id(), packageName, tag, version.get().component().getId());
        log.info("npm dist-tag {} of {} in {} points at {}", tag, packageName, repo.name(), number);
        return new CreatedResponse(packageName, Map.of());
    }

    /** {@code DELETE -/package/{name}/dist-tags/{tag}} */
    public FormatResponse removeDistTag(RepositoryConfig repo, String packageName, String tag) {
        Optional<FormatResponse> refusal = WritePolicyGuard.refuseWrite(repo);
        if (refusal.isPresent()) {
            return refusal.get();
        }
        if (NpmDistTags.LATEST.equals(tag)) {
            return error(400, "The dist-tag latest cannot be removed, only moved to another version");
        }
        if (!distTags.remove(repo.id(), packageName, tag)) {
            return error(404, tag + " is not a dist-tag of " + packageName);
        }
        log.info("npm dist-tag {} of {} in {} removed", tag, packageName, repo.name());
        return json(Map.of("ok", true));
    }

    /**
     * A package document sent back without a tarball. npm does that in two cases:
     *
     * <ul>
     *   <li>{@code npm deprecate}: every version is there, some with a different
     *       {@code deprecated}.
     *   <li>the first step of {@code npm unpublish <pkg>@<version>}: the version is missing.
     *       Nothing is deleted here. npm deletes the tarball in the next step, and
     *       {@link #unpublishVersion} removes the version with it, so a deletion always is a
     *       DELETE request — for the access rules as well as for the audit log.
     * </ul>
     */
    public FormatResponse updateDocument(RepositoryConfig repo, String packageName, JsonNode document) {
        List<Version> versions = packages.versions(repo, packageName);
        JsonNode sent = document.path("versions");
        List<String> known = versions.stream().map(Version::number).toList();
        for (var names = sent.fieldNames(); names.hasNext(); ) {
            String number = names.next();
            if (!known.contains(number)) {
                return error(400, "Missing or empty '_attachments' in publish payload: "
                        + packageName + "@" + number + " is not published here");
            }
        }
        if (sent.isEmpty()) {
            return error(400, "Missing or empty 'versions' in publish payload");
        }
        if (document.has("_rev") && !isCurrent(repo, packageName, versions, document.get("_rev").asText())) {
            return changedMeanwhile(packageName);
        }

        boolean changed = false;
        for (Version version : versions) {
            JsonNode node = sent.get(version.number());
            String message = node == null ? null : NpmManifest.storable(node.path("deprecated").asText(""));
            if (message != null && !message.equals(Objects.requireNonNullElse(version.deprecated(), ""))) {
                Optional<FormatResponse> refusal = WritePolicyGuard.refuseChange(repo, "deprecation of " + version.number());
                if (refusal.isPresent()) {
                    return refusal.get();
                }
                componentRepository.mergeAttributes(
                        version.component().getId(),
                        write(Map.of(NpmManifest.DEPRECATED_ATTRIBUTE, message)));
                changed = true;
                log.info("npm package {}@{} in {} {}", packageName, version.number(), repo.name(),
                        message.isEmpty() ? "is no longer deprecated" : "deprecated: " + message);
            }
        }
        return changed ? new CreatedResponse(packageName, Map.of()) : json(Map.of("ok", true));
    }

    /** {@code DELETE {name}/-rev/{rev}}: removes every version of the package. */
    public FormatResponse unpublish(RepositoryConfig repo, String packageName, String revision) {
        List<Version> versions = packages.versions(repo, packageName);
        if (versions.isEmpty()) {
            return notFound(packageName);
        }
        if (!isCurrent(repo, packageName, versions, revision)) {
            return changedMeanwhile(packageName);
        }
        versions.forEach(version -> componentService.deleteComponentWithAssets(version.component().getId()));
        log.info("Unpublished npm package {} from {} ({} versions)", packageName, repo.name(), versions.size());
        return json(Map.of("ok", true));
    }

    /** {@code DELETE} of a tarball: the version goes with it, nothing could install it any more. */
    public FormatResponse unpublishVersion(RepositoryConfig repo, String tarballPath) {
        Optional<AssetEntity> tarball = assetRepository.findByRepositoryIdAndPath(repo.id(), tarballPath);
        if (tarball.isEmpty()) {
            return new NotFoundResponse("Asset not found: " + tarballPath);
        }
        if (tarball.get().getComponentId() == null
                || !componentService.deleteComponentWithAssets(tarball.get().getComponentId())) {
            assetService.deleteAsset(tarball.get().getId());
        }
        return json(Map.of("ok", true));
    }

    private boolean isCurrent(
            RepositoryConfig repo, String packageName, List<Version> versions, String revision) {
        Map<String, String> tags = distTags.of(repo.id(), packageName, versions);
        return NpmPackageMetadataBuilder.revision(versions, tags).equals(revision);
    }

    private FormatResponse changedMeanwhile(String packageName) {
        return error(409, packageName + " was changed in the meantime, run the command again");
    }

    private static FormatResponse notFound(String packageName) {
        return new NotFoundResponse("Package not found: " + packageName);
    }

    private FormatResponse json(Map<String, ?> content) {
        byte[] bytes = write(content).getBytes(StandardCharsets.UTF_8);
        return new ContentResponse(
                new ByteArrayInputStream(bytes), "application/json", bytes.length, Map.of(), Map.of());
    }

    /** npm prints the field {@code error} of the response body. */
    private FormatResponse error(int status, String message) {
        return new ErrorResponseWithHeaders(status, message, Map.of(), write(Map.of("error", message)));
    }

    private String write(Map<String, ?> content) {
        try {
            return objectMapper.writeValueAsString(content);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
