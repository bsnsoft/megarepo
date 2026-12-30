package de.bsnsoft.megarepo.format.npm.publish;

import com.fasterxml.jackson.core.Base64Variant;
import com.fasterxml.jackson.core.Base64Variants;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.format.npm.registry.NpmDistTags;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages.Version;
import de.bsnsoft.megarepo.format.npm.registry.NpmManifest;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMaintenance;
import de.bsnsoft.megarepo.format.npm.scope.ScopedPackageResolver;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarball;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.assets.StagedBlob;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Stores published package versions.
 *
 * <p>{@code npm publish} sends one JSON object with the package document and, in
 * {@code _attachments}, the tarballs in base64. The body is read as a stream: the document is
 * small, and each tarball goes straight into the blob store.
 */
@Component
public class NpmPublishHandler {

    private static final Logger log = LoggerFactory.getLogger(NpmPublishHandler.class);
    private static final String CONTENT_TYPE = "application/gzip";
    private static final String ATTACHMENTS = "_attachments";
    private static final Base64Variant BASE64 = Base64Variants.MIME_NO_LINEFEEDS.withPaddingAllowed();

    private final AssetStore assetStore;
    private final ScopedPackageResolver scopeResolver;
    private final NpmHostedPackages packages;
    private final NpmDistTags distTags;
    private final NpmPackageMaintenance maintenance;
    private final NpmTarballReader tarballReader;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NpmPublishHandler(
            AssetStore assetStore,
            ScopedPackageResolver scopeResolver,
            NpmHostedPackages packages,
            NpmDistTags distTags,
            NpmPackageMaintenance maintenance,
            NpmTarballReader tarballReader) {
        this.assetStore = assetStore;
        this.scopeResolver = scopeResolver;
        this.packages = packages;
        this.distTags = distTags;
        this.maintenance = maintenance;
        this.tarballReader = tarballReader;
    }

    public FormatResponse handlePublish(
            RepositoryConfig repo, String packageName, HttpServletRequest request) {
        // By file name, null for an attachment without content
        Map<String, StagedBlob> tarballs = new LinkedHashMap<>();
        try {
            return publish(repo, packageName, request, tarballs);
        } catch (IOException e) {
            return unreadable(packageName, e);
        } catch (IllegalArgumentException e) {
            log.warn("Failed to process npm publish for package={}: {}", packageName, e.getMessage());
            return new ErrorResponse(400, "Invalid publish payload: " + e.getMessage());
        } catch (DataIntegrityViolationException e) {
            // The message is a statement of the database, which is not for the client.
            log.error("Failed to process npm publish for package={}: {}", packageName, e.getMessage());
            return new ErrorResponse(400, "Invalid publish payload: a value in it cannot be stored, "
                    + "because it is too long for example");
        } catch (RuntimeException e) {
            // The blob stores wrap what goes wrong while they copy
            if (e.getCause() instanceof JsonProcessingException malformed) {
                return unreadable(packageName, malformed);
            }
            throw e;
        } finally {
            tarballs.values().stream().filter(Objects::nonNull).forEach(StagedBlob::close);
        }
    }

    private static FormatResponse unreadable(String packageName, IOException cause) {
        log.warn("Failed to read npm publish body for package={}: {}", packageName, cause.getMessage());
        return new ErrorResponse(400, "Failed to read publish payload: " + cause.getMessage());
    }

    private FormatResponse publish(
            RepositoryConfig repo, String packageName, HttpServletRequest request, Map<String, StagedBlob> tarballs)
            throws IOException {
        InputStream body = request.getInputStream();
        ObjectNode document = objectMapper.createObjectNode();
        try (JsonParser parser = objectMapper.getFactory().createParser(body)) {
            // The router reads what is left if the package is refused
            parser.disable(JsonParser.Feature.AUTO_CLOSE_SOURCE);
            if (parser.nextToken() == JsonToken.START_OBJECT) {
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String field = parser.currentName();
                    parser.nextToken();
                    if (!field.equals(ATTACHMENTS)) {
                        document.set(field, parser.readValueAsTree());
                    } else if (parser.currentToken() != JsonToken.START_OBJECT) {
                        parser.skipChildren();
                    } else if (parser.nextToken() == JsonToken.FIELD_NAME) {
                        // npm sends the document first. A tarball that is refused anyway does
                        // not have to be stored.
                        Optional<FormatResponse> refusal = document.has("versions")
                                ? refusal(repo, packageName, document)
                                : Optional.empty();
                        if (refusal.isPresent()) {
                            return refusal.get();
                        }
                        receiveTarballs(repo, parser, tarballs);
                    }
                }
            }
        }

        Optional<FormatResponse> noVersions = missingVersions(document);
        if (noVersions.isPresent()) {
            return noVersions.get();
        }
        // Without a tarball this is not a publish but a change to the package document, which is
        // how "npm deprecate" works.
        if (tarballs.isEmpty()) {
            return maintenance.updateDocument(repo, packageName, document);
        }
        return invalidTag(document).orElseGet(() -> storeVersions(repo, packageName, document, tarballs, request));
    }

    /** What speaks against a publish, as far as the document says it. */
    private Optional<FormatResponse> refusal(RepositoryConfig repo, String packageName, ObjectNode document) {
        Optional<FormatResponse> invalid = missingVersions(document).or(() -> invalidTag(document));
        if (invalid.isPresent()) {
            return invalid;
        }
        List<AssetUpload> versions = new ArrayList<>();
        document.get("versions").fieldNames().forEachRemaining(version -> {
            ComponentCoordinates coordinates = coordinates(packageName, version);
            versions.add(new AssetUpload(repo, null, null)
                    .component(coordinates)
                    .file(tarballPath(coordinates), CONTENT_TYPE, null));
        });
        Optional<FormatResponse> refusal = assetStore.refusal(versions);
        if (refusal.isEmpty()) {
            versions.forEach(assetStore::askFirewall);
        }
        return refusal;
    }

    private static Optional<FormatResponse> missingVersions(ObjectNode document) {
        JsonNode versions = document.path("versions");
        return versions.isObject() && !versions.isEmpty()
                ? Optional.empty()
                : Optional.of(new ErrorResponse(400, "Missing or empty 'versions' in publish payload"));
    }

    private static Optional<FormatResponse> invalidTag(ObjectNode document) {
        return requestedTags(document).keySet().stream()
                .filter(tag -> !NpmDistTags.isValidName(tag))
                .<FormatResponse>map(tag -> new ErrorResponse(400, "Invalid dist-tag: " + tag))
                .findFirst();
    }

    private static Map<String, String> requestedTags(ObjectNode document) {
        Map<String, String> tags = new LinkedHashMap<>();
        document.path("dist-tags").properties().forEach(tag -> tags.put(tag.getKey(), tag.getValue().asText()));
        return tags;
    }

    /** @param parser at the name of the first attachment */
    private void receiveTarballs(RepositoryConfig repo, JsonParser parser, Map<String, StagedBlob> tarballs)
            throws IOException {
        do {
            String filename = parser.currentName();
            tarballs.putIfAbsent(filename, null);
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                parser.skipChildren();
                continue;
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                boolean data = parser.currentName().equals("data");
                if (parser.nextToken() == JsonToken.VALUE_STRING && data) {
                    StagedBlob repeated = tarballs.put(filename, receiveTarball(repo, parser, filename));
                    if (repeated != null) {
                        repeated.close();
                    }
                } else {
                    parser.skipChildren();
                }
            }
        } while (parser.nextToken() == JsonToken.FIELD_NAME);
    }

    private StagedBlob receiveTarball(RepositoryConfig repo, JsonParser parser, String filename) {
        return assetStore.receive(repo, CONTENT_TYPE, out -> {
            try {
                parser.readBinaryValue(BASE64, out);
            } catch (IllegalArgumentException e) {
                throw new JsonParseException(parser, "Invalid base64 data for attachment: " + filename, e);
            }
        });
    }

    private FormatResponse storeVersions(
            RepositoryConfig repo,
            String packageName,
            ObjectNode document,
            Map<String, StagedBlob> tarballs,
            HttpServletRequest request) {
        List<String> numbers = new ArrayList<>();
        List<AssetUpload> uploads = new ArrayList<>();
        for (Map.Entry<String, JsonNode> version : document.get("versions").properties()) {
            ComponentCoordinates coordinates = coordinates(packageName, version.getKey());
            String filename = attachmentOf(coordinates, tarballs);
            StagedBlob tarball = tarballs.get(filename);
            if (tarball == null) {
                return new ErrorResponse(400, "Attachment missing 'data' field for: " + filename);
            }
            numbers.add(version.getKey());
            uploads.add(new AssetUpload(repo, request.getRemoteUser(), request.getRemoteAddr())
                    .component(coordinates)
                    .attributes(metadata(version.getValue(), readTarball(tarball)))
                    .file(tarballPath(coordinates), tarball));
        }

        Map<String, String> tags = requestedTags(document);
        FormatResponse result = store(repo, packageName, numbers, uploads, tags.isEmpty() ? null : tags);
        return result instanceof CreatedResponse ? new CreatedResponse(packageName, Map.of()) : result;
    }

    /**
     * Which of the attachments is the tarball of a version. Clients do not agree on its name: with
     * a scope it is {@code {name}-{version}.tgz}, {@code {scope}-{name}-{version}.tgz}, or
     * something else. The first one is taken then, there usually is no other.
     */
    private static String attachmentOf(ComponentCoordinates coordinates, Map<String, StagedBlob> tarballs) {
        String filename = coordinates.name() + "-" + coordinates.version() + ".tgz";
        if (tarballs.containsKey(filename)) {
            return filename;
        }
        if (coordinates.namespace() != null) {
            String scoped = coordinates.namespace().replaceFirst("^@", "") + "-" + filename;
            if (tarballs.containsKey(scoped)) {
                return scoped;
            }
        }
        return tarballs.keySet().iterator().next();
    }

    /**
     * Publishes a version from its tarball alone, as manual uploads (Web-UI / REST) do.
     *
     * @param packageJson the {@code package.json} of the package, which takes the place of the
     *     manifest a client sends
     * @param tarball what else the tarball says
     */
    public FormatResponse publishTarball(
            RepositoryConfig repo,
            String packageName,
            String version,
            JsonNode packageJson,
            NpmTarball tarball,
            BlobContent content,
            String username,
            String clientIp) {
        ComponentCoordinates coordinates = coordinates(packageName, version);
        AssetUpload upload = new AssetUpload(repo, username, clientIp)
                .component(coordinates)
                .attributes(metadata(packageJson, tarball))
                .file(tarballPath(coordinates), CONTENT_TYPE, content);
        return store(repo, packageName, List.of(version), List.of(upload), null);
    }

    /**
     * Stores versions and their tags together. Registry metadata needs no regeneration: it is
     * built dynamically from components/assets on every metadata GET.
     *
     * @param tags see {@link NpmDistTags#afterPublish}
     */
    private FormatResponse store(
            RepositoryConfig repo,
            String packageName,
            List<String> numbers,
            List<AssetUpload> uploads,
            Map<String, String> tags) {
        List<Version> before = packages.versions(repo, packageName);
        FormatResponse result = assetStore.store(uploads, components -> {
            Map<String, UUID> published = new LinkedHashMap<>();
            for (int i = 0; i < numbers.size(); i++) {
                published.put(numbers.get(i), components.get(i));
            }
            distTags.afterPublish(repo.id(), packageName, before, published, tags);
        });
        if (result instanceof CreatedResponse) {
            numbers.forEach(number ->
                    log.info("Published npm package {}@{} to repository {}", packageName, number, repo.name()));
        }
        return result;
    }

    /** Puts what the registry tells about a version into the attributes of its component. */
    private static UnaryOperator<Map<String, Object>> metadata(JsonNode version, NpmTarball tarball) {
        Map<String, Object> manifest =
                version instanceof ObjectNode source ? NpmManifest.prepare(source, tarball) : null;
        return existing -> {
            Map<String, Object> attributes = new HashMap<>(existing);
            if (version.has("description")) {
                attributes.put("description", version.get("description").asText());
            }
            if (version.has("keywords") && version.get("keywords").isArray()) {
                attributes.put("keywords", version.get("keywords").toString());
            }
            if (version.has("license")) {
                attributes.put("license", version.get("license").asText());
            }
            attributes.remove(NpmManifest.ATTRIBUTE);
            attributes.remove(NpmManifest.ERROR_ATTRIBUTE);
            if (manifest != null) {
                attributes.put(NpmManifest.ATTRIBUTE, manifest);
                if (!version.path("deprecated").asText("").isEmpty()) {
                    attributes.put(NpmManifest.DEPRECATED_ATTRIBUTE, version.get("deprecated").asText());
                }
            }
            return attributes;
        };
    }

    private ComponentCoordinates coordinates(String packageName, String version) {
        return new ComponentCoordinates(
                scopeResolver.isScoped(packageName) ? scopeResolver.getScope(packageName) : null,
                scopeResolver.getPackageName(packageName),
                version,
                Map.of());
    }

    private static String tarballPath(ComponentCoordinates coordinates) {
        return NpmHostedPackages.tarballPath(coordinates.namespace(), coordinates.name(), coordinates.version());
    }

    /** What the tarball says beyond the manifest, or {@code null} if it cannot be read. */
    private NpmTarball readTarball(StagedBlob tarball) {
        try (InputStream content = tarball.open()) {
            return tarballReader.read(content).orElse(null);
        } catch (IOException e) {
            return null;
        }
    }
}
