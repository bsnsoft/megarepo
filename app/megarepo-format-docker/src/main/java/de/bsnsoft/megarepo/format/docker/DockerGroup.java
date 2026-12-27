package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.format.docker.DockerAssets.Origin;
import de.bsnsoft.megarepo.format.docker.DockerAssets.WrongDigestException;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.security.rbac.RepositoryAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * What a group of Docker repositories needs beyond asking its members in turn: lists that cover
 * all of them, and pushes that rely on layers of another member.
 */
@Component
public class DockerGroup {

    private static final Logger log = LoggerFactory.getLogger(DockerGroup.class);

    private final GroupMemberResolver groupMemberResolver;
    private final RepositoryConfigService repositories;
    private final AssetJpaRepository assetRepository;
    private final AssetStore assetStore;
    private final DockerAssets assets;
    private final DockerProxy proxy;
    private final RoutingRules routingRules;
    private final RepositoryAccess access;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public DockerGroup(
            GroupMemberResolver groupMemberResolver,
            RepositoryConfigService repositories,
            AssetJpaRepository assetRepository,
            AssetStore assetStore,
            DockerAssets assets,
            DockerProxy proxy,
            RoutingRules routingRules,
            RepositoryAccess access) {
        this.groupMemberResolver = groupMemberResolver;
        this.repositories = repositories;
        this.assetRepository = assetRepository;
        this.assetStore = assetStore;
        this.assets = assets;
        this.proxy = proxy;
        this.routingRules = routingRules;
        this.access = access;
    }

    // ---- Lists ----

    /**
     * Combines lists of tags or images.
     *
     * <p>A member can send its list in pages. Then nothing may be listed behind the last name of
     * its page yet: the client continues with the last name it was given, and would skip the
     * names of that member in between.
     *
     * @param field the name of the list in the documents
     * @param limit how many names the client wants, {@code null} for all
     * @param self  the path of the list, for the link to the next page
     * @return empty if no member has a list
     */
    Optional<FormatResponse> merge(List<FormatResponse> memberResponses, String field, Integer limit, String self) {
        var names = new TreeSet<String>();
        var fields = new HashMap<String, Object>();
        String end = null;
        boolean found = false;
        for (FormatResponse response : memberResponses) {
            if (!(response instanceof ContentResponse content)) {
                continue;
            }
            JsonNode document;
            try {
                document = objectMapper.readTree(content.content().readNBytes(DockerProxy.MAX_DOCUMENT_BYTES));
            } catch (IOException e) {
                log.warn("Leaving out the unreadable list of a member: {}", e.getMessage());
                continue;
            }
            found = true;
            String last = null;
            for (JsonNode name : document.path(field)) { // "tags" is null for an image without any
                names.add(name.asText());
                last = last == null || name.asText().compareTo(last) > 0 ? name.asText() : last;
            }
            if (document.hasNonNull("name")) {
                fields.put("name", document.get("name").asText());
            }
            if (last != null && content.headers().containsKey("Link") && (end == null || last.compareTo(end) < 0)) {
                end = last;
            }
        }
        if (!found) {
            return Optional.empty();
        }

        boolean more = end != null;
        List<String> page = names.stream().toList();
        if (more) {
            String until = end;
            page = page.stream().filter(name -> name.compareTo(until) <= 0).toList();
        }
        if (limit != null && page.size() > limit) {
            page = page.subList(0, limit);
            more = true;
        }
        fields.put(field, page);
        Map<String, String> headers = new HashMap<>(DockerErrors.VERSION_HEADER);
        if (more && !page.isEmpty()) {
            headers.put("Link", "<%s?n=%d&last=%s>; rel=\"next\"".formatted(
                    self, limit == null ? page.size() : limit, URLEncoder.encode(page.getLast(), StandardCharsets.UTF_8)));
        }
        try {
            byte[] body = objectMapper.writeValueAsBytes(fields);
            return Optional.of(new ContentResponse(
                    new ByteArrayInputStream(body), "application/json", body.length, headers, Map.of()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- Push ----

    /**
     * Copies layers from other members into the one a push goes to.
     *
     * <p>Before it uploads a layer, a client asks the group whether that is there already. For the
     * layers of a base image the answer is often yes, because another member has them, typically
     * the proxy the base image was pulled through. The image has to be complete in its own
     * repository nevertheless: the other member may delete its copy at any time.
     *
     * <p>That reads from the group, so it takes the permission to. The filter chain has only asked
     * for the one to push, and whoever knows the digest of a layer could otherwise have it copied
     * to where they may read it.
     *
     * @param group   the name of the group the client has pushed to
     * @param member  the member that stores the image
     * @param digests the layers it does not have
     */
    void bring(String group, RepositoryConfig member, String image, Collection<String> digests, Origin origin)
            throws IOException {
        RepositoryConfig config = repositories.getRepository(group)
                .filter(repository -> repository.type() == RepositoryType.GROUP)
                .orElse(null);
        if (config == null || !access.mayUse(RepositoryAction.READ, config.format(), group)) {
            return;
        }
        List<RepositoryConfig> others = groupMemberResolver.resolveMembers(config).stream()
                .filter(other -> !other.id().equals(member.id()))
                .toList();
        for (String digest : digests) {
            for (RepositoryConfig other : others) {
                if (copy(other, member, image, digest, origin)) {
                    log.info("Copied layer {} from '{}' to '{}' for the push of {} to '{}'",
                            digest, other.name(), member.name(), image, group);
                    break;
                }
            }
        }
    }

    private boolean copy(RepositoryConfig from, RepositoryConfig to, String image, String digest, Origin origin)
            throws IOException {
        if (routingRules.refusedBy(from, DockerAssets.blobPath(image, digest)).isPresent()) {
            return false;
        }
        if (from.type() == RepositoryType.PROXY && !proxy.hasBlob(from, digest)
                && proxy.fetchBlob(from, image, digest).isPresent()) {
            return false; // Not in the cache, and the upstream does not have it or does not answer.
        }
        Blob source = open(from, digest).orElse(null);
        if (source == null) {
            return false;
        }
        try (source) {
            assets.storeBlob(to, image, digest, BlobContent.of(source.inputStream()), origin);
            return true;
        } catch (WrongDigestException e) {
            log.error("Layer {} in '{}' is damaged, not copying it", digest, from.name());
            return false;
        }
    }

    private Optional<Blob> open(RepositoryConfig repository, String digest) {
        return DockerDigest.hex(digest).stream()
                .flatMap(checksum -> assetRepository
                        .findByRepositoryIdAndChecksumSha256(repository.id(), checksum).stream())
                .filter(asset -> asset.getPath().contains("/blobs/"))
                .flatMap(asset -> assetStore.open(asset).stream())
                .findFirst();
    }
}
