package de.bsnsoft.megarepo.format.npm.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Builds the package document ("packument") of a hosted npm package. */
@Component
public class NpmPackageMetadataBuilder {

    /** The media type npm and pnpm use to request the abbreviated packument. */
    public static final String ABBREVIATED_MEDIA_TYPE = "application/vnd.npm.install-v1+json";

    /**
     * The fields of a version npm's registry keeps in the abbreviated document: what an
     * installation needs, and nothing else.
     */
    private static final List<String> ABBREVIATED_FIELDS = List.of(
            "name", "version", "deprecated",
            "dependencies", "optionalDependencies", "devDependencies", "bundleDependencies",
            "peerDependencies", "peerDependenciesMeta", "acceptDependencies",
            "bin", "directories", "dist", "engines", "os", "cpu", "libc", "funding",
            "_hasShrinkwrap", "hasInstallScript");

    /** Fields of the package itself, taken from the version tagged {@code latest}. */
    private static final List<String> PACKAGE_FIELDS = List.of(
            "description", "keywords", "license", "homepage", "repository", "bugs", "author", "contributors");

    private final NpmHostedPackages packages;
    private final NpmManifestBackfill manifests;
    private final NpmDistTags distTags;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NpmPackageMetadataBuilder(
            NpmHostedPackages packages, NpmManifestBackfill manifests, NpmDistTags distTags) {
        this.packages = packages;
        this.manifests = manifests;
        this.distTags = distTags;
    }

    /**
     * @param repositoryUrl where the client downloads the tarballs, with a trailing slash
     * @param abbreviated whether the client asked for the shorter document meant for
     *     installations ({@link #ABBREVIATED_MEDIA_TYPE})
     */
    public FormatResponse buildMetadata(
            RepositoryConfig repo, String packageName, String repositoryUrl, boolean abbreviated) {
        List<Version> versions = packages.versions(repo, packageName);
        if (versions.isEmpty()) {
            return new NotFoundResponse("Package not found: " + packageName);
        }

        try {
            Map<String, String> tags = distTags.of(repo.id(), packageName, versions);
            Instant modified = versions.stream()
                    .map(version -> version.component().getUpdatedAt())
                    .max(Comparator.naturalOrder())
                    .orElseThrow();

            ObjectNode versionNodes = objectMapper.createObjectNode();
            for (Version version : versions) {
                ObjectNode node = versionNode(packageName, version, repositoryUrl);
                versionNodes.set(version.number(), abbreviated ? node.retain(ABBREVIATED_FIELDS) : node);
            }

            ObjectNode root = objectMapper.createObjectNode();
            if (!abbreviated) {
                root.put("_id", packageName);
                root.put("_rev", revision(versions, tags));
            }
            root.put("name", packageName);
            if (abbreviated) {
                root.put("modified", modified.toString());
            } else {
                JsonNode latest = versionNodes.get(tags.get(NpmDistTags.LATEST));
                PACKAGE_FIELDS.stream().filter(latest::has).forEach(field -> root.set(field, latest.get(field)));
                ObjectNode time = root.putObject("time");
                time.put("created", versions.getFirst().component().getCreatedAt().toString());
                time.put("modified", modified.toString());
                versions.forEach(version ->
                        time.put(version.number(), version.component().getCreatedAt().toString()));
            }
            root.set("dist-tags", objectMapper.valueToTree(tags));
            root.set("versions", versionNodes);

            byte[] json = objectMapper.writeValueAsBytes(root);
            return new ContentResponse(
                    new ByteArrayInputStream(json),
                    abbreviated ? ABBREVIATED_MEDIA_TYPE : "application/json",
                    json.length,
                    Map.of("Vary", "Accept"),
                    Map.of());

        } catch (Exception e) {
            return new FormatResponse.ErrorResponse(500, "Failed to build package metadata: " + e.getMessage());
        }
    }

    private ObjectNode versionNode(String packageName, Version version, String repositoryUrl) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("name", packageName);
        node.put("version", version.number());
        if (version.component().getAttributes().get("description") instanceof String description) {
            node.put("description", description);
        }
        node.setAll(objectMapper.<ObjectNode>valueToTree(manifests.manifestOf(version)));

        // The address of the version, not a statement of its package.json.
        node.put("name", packageName);
        node.put("version", version.number());
        node.put("_id", packageName + "@" + version.number());
        if (version.deprecated() != null) {
            node.put("deprecated", version.deprecated());
        }

        AssetEntity tarball = version.tarball();
        ObjectNode dist = node.putObject("dist");
        dist.put("tarball", repositoryUrl + tarball.getPath());
        if (tarball.getChecksumSha1() != null) {
            dist.put("shasum", tarball.getChecksumSha1());
        }
        if (tarball.getChecksumSha512() != null) {
            byte[] hash = HexFormat.of().parseHex(tarball.getChecksumSha512());
            dist.put("integrity", "sha512-" + Base64.getEncoder().encodeToString(hash));
        }
        return node;
    }

    /**
     * A value that changes whenever versions, tags or deprecations of the package do. npm sends
     * it back with a change, which shows whether the change is based on the current state.
     */
    static String revision(List<Version> versions, Map<String, String> tags) {
        StringBuilder state = new StringBuilder();
        versions.forEach(version -> state
                .append(version.component().getId()).append(' ')
                .append(version.tarball().getChecksumSha1()).append(' ')
                .append(version.deprecated()).append('\n'));
        state.append(tags);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(state.toString().getBytes(StandardCharsets.UTF_8));
            return versions.size() + "-" + HexFormat.of().formatHex(hash, 0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
