package de.bsnsoft.megarepo.format.npm.registry;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarball;

import java.util.List;
import java.util.Map;

/**
 * The manifest of one package version, as it is stored with the component and served in the
 * package document.
 *
 * <p>npm plans an installation from the package document alone and opens the tarball only
 * afterwards. A field that is missing here — {@code dependencies} above all — is therefore
 * missing from the installation, whatever the {@code package.json} in the tarball says.
 */
public final class NpmManifest {

    /** Component attribute holding the manifest as a JSON object. */
    public static final String ATTRIBUTE = "manifest";

    /** Component attribute naming why no manifest could be read from the tarball. */
    public static final String ERROR_ATTRIBUTE = "manifestError";

    /** Component attribute holding the deprecation message; empty or absent if not deprecated. */
    public static final String DEPRECATED_ATTRIBUTE = "deprecated";

    private static final List<String> INSTALL_SCRIPTS = List.of("preinstall", "install", "postinstall");

    /**
     * Written by the registry, not the publisher ({@code dist}), kept separately because it
     * changes after the publish ({@code deprecated}), or no part of a version in npm's own
     * registry either, where it would repeat the readme in every version ({@code readme}).
     */
    private static final List<String> NOT_STORED = List.of("dist", "deprecated", "readme", "_attachments");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private NpmManifest() {}

    /**
     * Prepares a manifest for storage.
     *
     * @param source the version object of a publish request, or a {@code package.json}. The
     *     npm client normalizes the first before sending it; the few normalizations an
     *     installation depends on are repeated here for the second.
     * @param tarball what the tarball says, or {@code null} if it could not be read
     */
    public static Map<String, Object> prepare(ObjectNode source, NpmTarball tarball) {
        ObjectNode manifest = (ObjectNode) storable(source);
        manifest.remove(NOT_STORED);
        normalizeBin(manifest);
        if (!manifest.has("bundleDependencies") && manifest.has("bundledDependencies")) {
            manifest.set("bundleDependencies", manifest.remove("bundledDependencies"));
        }
        if (runsInstallScript(manifest, tarball)) {
            manifest.put("hasInstallScript", true);
        }
        if (tarball != null && tarball.shrinkwrap()) {
            manifest.put("_hasShrinkwrap", true);
        }
        return MAPPER.convertValue(manifest, MAP);
    }

    /** {@code "bin": "cli.js"} is short for a command named like the package. */
    private static void normalizeBin(ObjectNode manifest) {
        if (manifest.path("bin").isTextual() && manifest.path("name").isTextual()) {
            String name = manifest.get("name").asText();
            JsonNode target = manifest.get("bin");
            manifest.putObject("bin").set(name.substring(name.indexOf('/') + 1), target);
        }
    }

    /**
     * Whether npm has to run something after unpacking. The abbreviated document carries no
     * scripts, so this flag is all a client sees.
     */
    private static boolean runsInstallScript(ObjectNode manifest, NpmTarball tarball) {
        JsonNode scripts = manifest.path("scripts");
        if (INSTALL_SCRIPTS.stream().anyMatch(script -> !scripts.path(script).asText("").isBlank())) {
            return true;
        }
        JsonNode gypfile = manifest.path("gypfile");
        return gypfile.asBoolean(false)
                || tarball != null && tarball.bindingGyp() && gypfile.isMissingNode();
    }

    /**
     * A copy PostgreSQL can store: {@code jsonb} takes neither the character U+0000 nor half a
     * surrogate pair, both of which are valid in a {@code package.json}.
     */
    private static JsonNode storable(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode copy = MAPPER.createObjectNode();
            object.properties().forEach(field -> copy.set(storable(field.getKey()), storable(field.getValue())));
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = MAPPER.createArrayNode();
            array.forEach(element -> copy.add(storable(element)));
            return copy;
        }
        return node instanceof TextNode text ? TextNode.valueOf(storable(text.asText())) : node;
    }

    static String storable(String text) {
        if (text.chars().noneMatch(c -> c == 0 || Character.isSurrogate((char) c))) {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length());
        text.codePoints()
                .filter(codePoint -> codePoint != 0)
                .map(codePoint -> Character.getType(codePoint) == Character.SURROGATE ? 0xFFFD : codePoint)
                .forEach(result::appendCodePoint);
        return result.toString();
    }
}
