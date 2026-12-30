package de.bsnsoft.megarepo.format.maven.metadata;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.firewall.identity.VersionSchemes;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

@Component
public class MavenMetadataGenerator {

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final ComponentJpaRepository componentJpaRepository;
    private final AssetJpaRepository assetJpaRepository;
    private final AssetStore assetStore;

    public MavenMetadataGenerator(
            ComponentJpaRepository componentJpaRepository,
            AssetJpaRepository assetJpaRepository,
            AssetStore assetStore) {
        this.componentJpaRepository = componentJpaRepository;
        this.assetJpaRepository = assetJpaRepository;
        this.assetStore = assetStore;
    }

    /**
     * Generates artifact-level (A-level) maven-metadata.xml listing all versions
     * of a given groupId:artifactId in the repository.
     */
    public String generateMetadata(RepositoryConfig repo, String groupId, String artifactId) {
        List<ComponentEntity> components =
                componentJpaRepository.findByRepositoryIdAndNamespaceAndName(repo.id(), groupId, artifactId);

        List<String> versions = components.stream()
                .map(ComponentEntity::getVersion)
                .distinct()
                .sorted(VersionSchemes.MAVEN::compare)
                .toList();

        String latest = versions.isEmpty() ? null : versions.getLast();
        String release = versions.stream()
                .filter(v -> !v.endsWith("-SNAPSHOT"))
                .reduce((first, second) -> second)
                .orElse(null);

        String lastUpdated = TIMESTAMP_FORMAT.format(Instant.now());

        var model = new MavenMetadataModel(
                groupId,
                artifactId,
                null,
                new MavenMetadataModel.Versioning(latest, release, versions, lastUpdated, null, null));

        String xml = serializeToXml(model);

        storeMetadataAsset(repo, groupId, artifactId, null, xml);

        return xml;
    }

    /**
     * Generates version-level (V-level) maven-metadata.xml for a SNAPSHOT version: which file is the
     * current one of each kind.
     *
     * <p>{@code mvn deploy} stores files with a timestamp in their name, a manual upload stores them
     * as {@code -SNAPSHOT}. Both may be there, and what is named here must exist: Maven asks for the
     * name in {@code snapshotVersions}, Gradle for the one it makes from {@code snapshot}. Without a
     * timestamp both ask for {@code -SNAPSHOT}.
     */
    public String generateSnapshotMetadata(
            RepositoryConfig repo, String groupId, String artifactId, String version) {
        if (!version.endsWith("-SNAPSHOT")) {
            throw new IllegalArgumentException("Version must end with -SNAPSHOT: " + version);
        }

        List<SnapshotFile> files = componentJpaRepository
                .findByRepositoryIdAndNamespaceAndNameAndVersion(repo.id(), groupId, artifactId, version)
                .map(component -> assetJpaRepository.findByComponentId(component.getId(), Pageable.unpaged()).stream()
                        .flatMap(asset -> SnapshotFile.of(asset, artifactId, version).stream())
                        .sorted(Comparator.comparing(SnapshotFile::stored))
                        .toList())
                .orElse(List.of());

        Map<String, SnapshotFile> current = new TreeMap<>();
        files.forEach(file -> current.put(file.extension() + ":" + file.classifier(), file));
        List<MavenMetadataModel.SnapshotVersion> snapshotVersions = current.values().stream()
                .map(file -> new MavenMetadataModel.SnapshotVersion(
                        file.classifier(), file.extension(), file.version(), TIMESTAMP_FORMAT.format(file.stored())))
                .toList();

        // The next "mvn deploy" takes the number after this one, even if it is not of the current file.
        int buildNumber = files.stream().mapToInt(SnapshotFile::buildNumber).max().orElse(1);
        String timestamp = files.isEmpty() ? null : files.getLast().timestamp();

        var model = new MavenMetadataModel(
                groupId,
                artifactId,
                version,
                new MavenMetadataModel.Versioning(null, null, null, TIMESTAMP_FORMAT.format(Instant.now()),
                        new MavenMetadataModel.SnapshotInfo(timestamp, buildNumber), snapshotVersions));

        String xml = serializeToXml(model);

        storeMetadataAsset(repo, groupId, artifactId, version, xml);

        return xml;
    }

    /**
     * @param version    as in the name of the file: {@code 1.0-SNAPSHOT} or {@code 1.0-20260328.120000-3}
     * @param timestamp  {@code null} if the file has none
     * @param classifier {@code null} if the file has none
     */
    private record SnapshotFile(
            String version, String timestamp, int buildNumber, String classifier, String extension, Instant stored) {

        /** @return empty for files that are not named like the artifact */
        static Optional<SnapshotFile> of(AssetEntity asset, String artifactId, String version) {
            String base = version.substring(0, version.length() - "SNAPSHOT".length());
            var name = Pattern.compile(Pattern.quote(artifactId + "-" + base)
                            + "(SNAPSHOT|(\\d{8}\\.\\d{6})-(\\d{1,9}))(?:-([^.]+))?\\.(.+)")
                    .matcher(asset.getPath().substring(asset.getPath().lastIndexOf('/') + 1));
            if (!name.matches()) {
                return Optional.empty();
            }
            return Optional.of(new SnapshotFile(
                    base + name.group(1),
                    name.group(2),
                    name.group(3) == null ? 1 : Integer.parseInt(name.group(3)),
                    name.group(4),
                    name.group(5),
                    asset.getLastModified() == null ? Instant.EPOCH : asset.getLastModified()));
        }
    }

    public String serializeToXml(MavenMetadataModel model) {
        var sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<metadata>\n");
        if (model.groupId() != null) {
            appendElement(sb, "  ", "groupId", model.groupId());
        }
        if (model.artifactId() != null) {
            appendElement(sb, "  ", "artifactId", model.artifactId());
        }

        if (model.version() != null) {
            appendElement(sb, "  ", "version", model.version());
        }

        if (model.versioning() != null) {
            sb.append("  <versioning>\n");
            var v = model.versioning();

            if (v.latest() != null) {
                appendElement(sb, "    ", "latest", v.latest());
            }
            if (v.release() != null) {
                appendElement(sb, "    ", "release", v.release());
            }

            if (v.versions() != null && !v.versions().isEmpty()) {
                sb.append("    <versions>\n");
                for (String ver : v.versions()) {
                    appendElement(sb, "      ", "version", ver);
                }
                sb.append("    </versions>\n");
            }

            if (v.snapshot() != null) {
                sb.append("    <snapshot>\n");
                if (v.snapshot().timestamp() != null) {
                    appendElement(sb, "      ", "timestamp", v.snapshot().timestamp());
                }
                appendElement(sb, "      ", "buildNumber", String.valueOf(v.snapshot().buildNumber()));
                sb.append("    </snapshot>\n");
            }

            if (v.snapshotVersions() != null && !v.snapshotVersions().isEmpty()) {
                sb.append("    <snapshotVersions>\n");
                for (var sv : v.snapshotVersions()) {
                    sb.append("      <snapshotVersion>\n");
                    if (sv.classifier() != null && !sv.classifier().isEmpty()) {
                        appendElement(sb, "        ", "classifier", sv.classifier());
                    }
                    appendElement(sb, "        ", "extension", sv.extension());
                    appendElement(sb, "        ", "value", sv.value());
                    appendElement(sb, "        ", "updated", sv.updated());
                    sb.append("      </snapshotVersion>\n");
                }
                sb.append("    </snapshotVersions>\n");
            }

            if (v.lastUpdated() != null) {
                appendElement(sb, "    ", "lastUpdated", v.lastUpdated());
            }
            sb.append("  </versioning>\n");
        }

        if (model.plugins() != null) {
            sb.append("  <plugins>\n");
            for (var plugin : model.plugins()) {
                sb.append("    <plugin>\n");
                if (plugin.name() != null) {
                    appendElement(sb, "      ", "name", plugin.name());
                }
                appendElement(sb, "      ", "prefix", plugin.prefix());
                appendElement(sb, "      ", "artifactId", plugin.artifactId());
                sb.append("    </plugin>\n");
            }
            sb.append("  </plugins>\n");
        }

        sb.append("</metadata>\n");
        return sb.toString();
    }

    public MavenMetadataModel parseFromXml(String xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new StringReader(xml)));
            doc.getDocumentElement().normalize();

            Element root = doc.getDocumentElement();

            String groupId = getChildText(root, "groupId");
            String artifactId = getChildText(root, "artifactId");
            String version = getChildText(root, "version");

            MavenMetadataModel.Versioning versioning = null;
            NodeList versioningNodes = root.getElementsByTagName("versioning");
            if (versioningNodes.getLength() > 0) {
                Element versioningEl = (Element) versioningNodes.item(0);
                versioning = parseVersioning(versioningEl);
            }

            return new MavenMetadataModel(groupId, artifactId, version, versioning, parsePlugins(root));
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to parse maven-metadata.xml", e);
        }
    }

    private List<MavenMetadataModel.Plugin> parsePlugins(Element root) {
        List<MavenMetadataModel.Plugin> plugins = new ArrayList<>();
        NodeList nodes = root.getElementsByTagName("plugin");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element plugin = (Element) nodes.item(i);
            plugins.add(new MavenMetadataModel.Plugin(
                    getChildText(plugin, "name"), getChildText(plugin, "prefix"), getChildText(plugin, "artifactId")));
        }
        return plugins.isEmpty() ? null : plugins;
    }

    private MavenMetadataModel.Versioning parseVersioning(Element el) {
        String latest = getChildText(el, "latest");
        String release = getChildText(el, "release");
        String lastUpdated = getChildText(el, "lastUpdated");

        List<String> versions = new ArrayList<>();
        NodeList versionsNodes = el.getElementsByTagName("versions");
        if (versionsNodes.getLength() > 0) {
            Element versionsEl = (Element) versionsNodes.item(0);
            NodeList versionNodes = versionsEl.getElementsByTagName("version");
            for (int i = 0; i < versionNodes.getLength(); i++) {
                versions.add(versionNodes.item(i).getTextContent().trim());
            }
        }

        MavenMetadataModel.SnapshotInfo snapshot = null;
        NodeList snapshotNodes = el.getElementsByTagName("snapshot");
        if (snapshotNodes.getLength() > 0) {
            Element snapshotEl = (Element) snapshotNodes.item(0);
            String timestamp = getChildText(snapshotEl, "timestamp");
            String buildNumberStr = getChildText(snapshotEl, "buildNumber");
            int buildNumber = buildNumberStr != null ? Integer.parseInt(buildNumberStr) : 0;
            snapshot = new MavenMetadataModel.SnapshotInfo(timestamp, buildNumber);
        }

        List<MavenMetadataModel.SnapshotVersion> snapshotVersions = new ArrayList<>();
        NodeList svNodes = el.getElementsByTagName("snapshotVersion");
        for (int i = 0; i < svNodes.getLength(); i++) {
            Element svEl = (Element) svNodes.item(i);
            snapshotVersions.add(new MavenMetadataModel.SnapshotVersion(
                    getChildText(svEl, "classifier"),
                    getChildText(svEl, "extension"),
                    getChildText(svEl, "value"),
                    getChildText(svEl, "updated")));
        }

        return new MavenMetadataModel.Versioning(
                latest,
                release,
                versions.isEmpty() ? null : versions,
                lastUpdated,
                snapshot,
                snapshotVersions.isEmpty() ? null : snapshotVersions);
    }

    private String getChildText(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element element && tagName.equals(element.getTagName())) {
                String text = element.getTextContent();
                return text != null && !text.isBlank() ? text.trim() : null;
            }
        }
        return null;
    }

    private void appendElement(StringBuilder sb, String indent, String tag, String value) {
        sb.append(indent).append('<').append(tag).append('>');
        sb.append(escapeXml(value));
        sb.append("</").append(tag).append(">\n");
    }

    private String escapeXml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private void storeMetadataAsset(
            RepositoryConfig repo, String groupId, String artifactId, String version, String xml) {
        String groupPath = groupId.replace('.', '/');
        String path = version != null
                ? groupPath + "/" + artifactId + "/" + version + "/maven-metadata.xml"
                : groupPath + "/" + artifactId + "/maven-metadata.xml";

        assetStore.record(new AssetUpload(repo, null, null)
                .file(path, "application/xml", BlobContent.of(xml.getBytes(StandardCharsets.UTF_8)))
                .generated());
    }
}
