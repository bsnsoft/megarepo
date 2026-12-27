package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * What a format wants to have stored: the files of one component, and everything about them only
 * the format knows. The rest is done by {@link AssetStore}.
 */
public final class AssetUpload {

    /** Either {@code content}, which is still to be received, or {@code staged}. */
    record File(String path, String contentType, BlobContent content, StagedBlob staged) {}

    private final RepositoryConfig repository;
    private final String user;
    private final String ip;
    private final List<File> files = new ArrayList<>();

    private ComponentCoordinates component;
    private UnaryOperator<Map<String, Object>> attributes;
    private ReplaceRule replaceRule = ReplaceRule.WRITE_POLICY;
    private boolean identifiedByDigest;
    private boolean generated;

    /**
     * @param repository where the files go; through a group, the writable member
     * @param user       who uploads them
     * @param ip         from where, may be {@code null}
     */
    public AssetUpload(RepositoryConfig repository, String user, String ip) {
        this.repository = repository;
        this.user = user;
        this.ip = ip;
    }

    /** A file whose content is still to be received. */
    public AssetUpload file(String path, String contentType, BlobContent content) {
        files.add(new File(path, contentType, content, null));
        return this;
    }

    /** A file whose content the format had to look into first. */
    public AssetUpload file(String path, StagedBlob content) {
        files.add(new File(path, content.contentType(), null, content));
        return this;
    }

    /** The component the files belong to. Without one, they are metadata. */
    public AssetUpload component(ComponentCoordinates coordinates) {
        this.component = coordinates;
        return this;
    }

    /**
     * Changes the attributes of the component, together with its files.
     *
     * @param change gets the attributes there are, empty for a new component. May be called more
     *     than once
     */
    public AssetUpload attributes(UnaryOperator<Map<String, Object>> change) {
        this.attributes = change;
        return this;
    }

    public AssetUpload replace(ReplaceRule rule) {
        this.replaceRule = rule;
        return this;
    }

    /** The component has no package coordinates; the firewall knows it by the digest of its file. */
    public AssetUpload identifiedByDigest() {
        this.identifiedByDigest = true;
        return this;
    }

    /** MegaRepo has made the files itself. */
    public AssetUpload generated() {
        this.generated = true;
        return this;
    }

    RepositoryConfig repository() {
        return repository;
    }

    String user() {
        return user;
    }

    String ip() {
        return ip;
    }

    List<File> files() {
        return files;
    }

    /** The first file: the package itself, if there are others that describe it. */
    public String path() {
        return files.getFirst().path();
    }

    public List<String> paths() {
        return files.stream().map(File::path).toList();
    }

    public ComponentCoordinates component() {
        return component;
    }

    /** What to do with the attributes of the component, {@code null} for nothing. */
    public UnaryOperator<Map<String, Object>> attributes() {
        return attributes;
    }

    public ReplaceRule replaceRule() {
        return replaceRule;
    }

    boolean isIdentifiedByDigest() {
        return identifiedByDigest;
    }

    boolean isGenerated() {
        return generated;
    }
}
