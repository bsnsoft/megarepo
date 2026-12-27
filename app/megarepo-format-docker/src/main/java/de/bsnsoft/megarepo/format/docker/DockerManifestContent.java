package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * What a manifest refers to.
 *
 * @param mediaType     the {@code mediaType} field, if there is one
 * @param requiredBlobs digests of the layers and the config without which the image cannot
 *                      be pulled
 * @param children      digests listed by an index: the manifests of the single platforms,
 *                      further indexes, or blobs (BuildKit stores its cache this way)
 * @param subject       the manifest this one is attached to, for instance as its signature
 */
record DockerManifestContent(
        Optional<String> mediaType, Set<String> requiredBlobs, Set<String> children, Optional<String> subject) {

    static final DockerManifestContent EMPTY =
            new DockerManifestContent(Optional.empty(), Set.of(), Set.of(), Optional.empty());

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** @throws IOException if this is not a manifest */
    static DockerManifestContent parse(byte[] json) throws IOException {
        JsonNode root = readObject(json);
        if (!root.has("schemaVersion") && !root.has("mediaType")) {
            throw new IOException("not a manifest: neither schemaVersion nor mediaType");
        }

        Set<String> requiredBlobs = new LinkedHashSet<>();
        addRequired(root.path("config"), "digest", requiredBlobs);
        root.path("layers").forEach(layer -> addRequired(layer, "digest", requiredBlobs));
        // OCI artifact manifests (withdrawn before OCI 1.1) and Docker's schema 1
        root.path("blobs").forEach(blob -> addRequired(blob, "digest", requiredBlobs));
        root.path("fsLayers").forEach(layer -> addRequired(layer, "blobSum", requiredBlobs));

        Set<String> children = new LinkedHashSet<>();
        root.path("manifests").forEach(child -> addDigest(child.path("digest"), children));

        return new DockerManifestContent(
                Optional.ofNullable(root.path("mediaType").asText(null)).filter(type -> !type.isBlank()),
                requiredBlobs,
                children,
                Optional.of(root.path("subject").path("digest").asText("")).filter(DockerDigest::isValid));
    }

    /**
     * Every digest a document mentions, in whatever field. This is what the garbage collector
     * goes by: looking at the known fields only would delete the layers of whatever manifest
     * type comes next.
     *
     * @throws IOException if the document is empty, cut off, or anything else than a JSON object
     */
    static Set<String> digestsIn(byte[] json) throws IOException {
        Set<String> digests = new LinkedHashSet<>();
        collectDigests(readObject(json), digests);
        return digests;
    }

    private static JsonNode readObject(byte[] json) throws IOException {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IOException("not a manifest: not a JSON document", e);
        }
        if (root == null || !root.isObject()) {
            throw new IOException("not a manifest: not a JSON object");
        }
        return root;
    }

    /**
     * Content that has its own address ({@code urls}, the base layers of Windows images) or
     * is part of the descriptor ({@code data}) is not necessarily uploaded.
     */
    private static void addRequired(JsonNode descriptor, String field, Set<String> digests) {
        if (descriptor.path("urls").isEmpty() && !descriptor.has("data")) {
            String digest = descriptor.path(field).asText("");
            if (!digest.isEmpty()) {
                digests.add(digest);
            }
        }
    }

    private static void collectDigests(JsonNode node, Set<String> digests) {
        if (node.isValueNode()) {
            addDigest(node, digests);
        } else {
            node.forEach(child -> collectDigests(child, digests));
        }
    }

    private static void addDigest(JsonNode value, Set<String> digests) {
        if (value.isTextual() && DockerDigest.isValid(value.asText())) {
            digests.add(value.asText());
        }
    }
}
