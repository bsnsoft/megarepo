package de.bsnsoft.megarepo.format.maven.metadata;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.firewall.identity.VersionSchemes;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Leaves out of {@code maven-metadata.xml} what the repository no longer has.
 *
 * <p>The client writes this file: "mvn deploy" reads it, adds its version and sends it back. Nobody
 * does so when a version is deleted, by a cleanup policy, in the web UI or through the API. The list
 * would go on offering it, and a build with a version range or {@code LATEST} would choose it and
 * fail.
 *
 * <p>So the list is compared with the repository whenever it is read. The file itself is not
 * changed: at the same moment a client could be about to write it, and one of the two versions
 * would be lost. The next deployment stores what it has read here.
 */
@Component
public class HostedMetadata {

    private static final Pattern VERSIONS = Pattern.compile("<versions>.*?</versions>", Pattern.DOTALL);
    private static final Pattern VERSION = Pattern.compile("\\s*<version>\\s*([^<]*?)\\s*</version>");

    private final ComponentJpaRepository components;

    public HostedMetadata(ComponentJpaRepository components) {
        this.components = components;
    }

    /**
     * @param path   of the {@code maven-metadata.xml}
     * @param stored the file; its content is read to the end unless it is returned
     * @return the same response if there is nothing to leave out, and 404 if nothing is left
     */
    public FormatResponse current(UUID repositoryId, String path, ContentResponse stored) {
        Directory directory = Directory.of(path).orElse(null);
        if (directory == null) {
            return stored;
        }
        if (directory.isSnapshot()) {
            return components.existsByRepositoryIdAndNamespaceAndNameAndVersion(
                            repositoryId, directory.groupId(), directory.artifactId(), directory.version())
                    ? stored
                    : gone(path, stored);
        }
        byte[] content = readAll(stored);
        String xml = new String(content, StandardCharsets.UTF_8);
        List<String> listed = versionsIn(xml);
        Set<String> there = listed.isEmpty()
                ? Set.of() // The list of the plugins of a group.
                : components.findVersions(repositoryId, directory.groupId(), directory.artifactId());
        List<String> left = listed.stream().filter(there::contains).toList();
        if (left.size() == listed.size()) {
            return new ContentResponse(new ByteArrayInputStream(content), stored.contentType(), content.length,
                    stored.headers(), stored.checksums());
        }
        if (left.isEmpty()) {
            return gone(path, stored);
        }
        byte[] shorter = without(xml, left).getBytes(StandardCharsets.UTF_8);
        return new ContentResponse(new ByteArrayInputStream(shorter), stored.contentType(), shorter.length,
                stored.headers(), checksums(shorter));
    }

    /** Whether there is something in the repository that this {@code maven-metadata.xml} is about. */
    public boolean isNeeded(UUID repositoryId, String path) {
        return Directory.of(path).map(directory -> directory.isSnapshot()
                        ? components.existsByRepositoryIdAndNamespaceAndNameAndVersion(
                                repositoryId, directory.groupId(), directory.artifactId(), directory.version())
                        : components.existsByRepositoryIdAndNamespaceAndName(
                                        repositoryId, directory.groupId(), directory.artifactId())
                                // The plugins of a group are listed one directory further up.
                                || components.existsByRepositoryIdAndNamespace(
                                        repositoryId, directory.groupId() + "." + directory.artifactId()))
                .orElse(true);
    }

    /** By algorithm, in hexadecimal. */
    public static Map<String, String> checksums(byte[] content) {
        return Map.of(
                "md5", digest(content, "MD5"),
                "sha1", digest(content, "SHA-1"),
                "sha256", digest(content, "SHA-256"),
                "sha512", digest(content, "SHA-512"));
    }

    private static String digest(byte[] content, String algorithm) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> versionsIn(String xml) {
        List<String> versions = new ArrayList<>();
        Matcher list = VERSIONS.matcher(xml);
        while (list.find()) {
            VERSION.matcher(list.group()).results().forEach(version -> versions.add(version.group(1)));
        }
        return versions;
    }

    /** Changes nothing else, whoever has written the file and whatever else it contains. */
    private static String without(String xml, List<String> left) {
        Set<String> kept = new HashSet<>(left);
        String shorter = VERSIONS.matcher(xml).replaceAll(list -> Matcher.quoteReplacement(
                VERSION.matcher(list.group()).replaceAll(version ->
                        kept.contains(version.group(1)) ? Matcher.quoteReplacement(version.group()) : "")));
        shorter = pointTo(shorter, "latest", kept, newest(left.stream().toList()));
        return pointTo(shorter, "release", kept, newest(left.stream().filter(v -> !isSnapshot(v)).toList()));
    }

    /** @param replacement for a version that is gone, {@code null} if there is none */
    private static String pointTo(String xml, String element, Set<String> kept, String replacement) {
        Pattern pattern = Pattern.compile("(\\s*)<" + element + ">\\s*([^<]*?)\\s*</" + element + ">");
        return pattern.matcher(xml).replaceFirst(match -> {
            if (kept.contains(match.group(2))) {
                return Matcher.quoteReplacement(match.group());
            }
            return replacement == null ? "" : Matcher.quoteReplacement(
                    match.group(1) + "<" + element + ">" + replacement + "</" + element + ">");
        });
    }

    private static String newest(List<String> versions) {
        return versions.stream().max(VersionSchemes.MAVEN::compare).orElse(null);
    }

    private static boolean isSnapshot(String version) {
        return version.endsWith("-SNAPSHOT");
    }

    private static NotFoundResponse gone(String path, ContentResponse stored) {
        try (InputStream content = stored.content()) {
            return new NotFoundResponse("All versions have been deleted: " + path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] readAll(ContentResponse stored) {
        try (InputStream content = stored.content()) {
            return content.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read maven-metadata.xml", e);
        }
    }

    /** @param version {@code null} unless the file is about one snapshot version */
    private record Directory(String groupId, String artifactId, String version) {

        /** @return empty if the path is too short to belong to an artifact */
        static Optional<Directory> of(String path) {
            String[] segments = path.split("/");
            int end = segments.length - 1; // the file
            String version = end >= 3 && HostedMetadata.isSnapshot(segments[end - 1]) ? segments[--end] : null;
            return end < 2
                    ? Optional.empty()
                    : Optional.of(new Directory(
                            String.join(".", List.of(segments).subList(0, end - 1)), segments[end - 1], version));
        }

        boolean isSnapshot() {
            return version != null;
        }
    }
}
