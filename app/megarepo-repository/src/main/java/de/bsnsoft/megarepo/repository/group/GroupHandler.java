package de.bsnsoft.megarepo.repository.group;

import de.bsnsoft.megarepo.core.format.FormatPlugin;
import de.bsnsoft.megarepo.core.format.FormatRegistry;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.core.security.UploadPermission;
import de.bsnsoft.megarepo.repository.HostedPaths;
import de.bsnsoft.megarepo.repository.proxy.UpstreamPatience;
import de.bsnsoft.megarepo.repository.proxy.UpstreamPatience.Attempt;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class GroupHandler {

    private static final Logger log = LoggerFactory.getLogger(GroupHandler.class);

    private final GroupMemberResolver groupMemberResolver;
    private final FormatRegistry formatRegistry;
    private final RoutingRules routingRules;
    private final CallerPermissions caller;
    private final HostedPaths hostedPaths;
    private final Duration waitPerProxy;

    /**
     * @param waitPerProxy how long to wait for the upstream of a proxy to start answering while
     *     there are other members to ask; zero waits as long as the proxy itself would
     */
    public GroupHandler(
            GroupMemberResolver groupMemberResolver,
            FormatRegistry formatRegistry,
            RoutingRules routingRules,
            CallerPermissions caller,
            HostedPaths hostedPaths,
            @Value("${megarepo.proxy.group-wait-timeout:10s}") Duration waitPerProxy) {
        this.groupMemberResolver = groupMemberResolver;
        this.formatRegistry = formatRegistry;
        this.routingRules = routingRules;
        this.caller = caller;
        this.hostedPaths = hostedPaths;
        this.waitPerProxy = waitPerProxy;
    }

    /**
     * Names the members that are missing from a metadata document, as far as the caller may know
     * them. Absent when it is complete.
     */
    static final String INCOMPLETE_HEADER = "X-MegaRepo-Incomplete";

    private static final String[] CHECKSUM_EXTENSIONS = {".md5", ".sha1", ".sha256", ".sha512"};

    /**
     * A group's answer to a GET, together with the member repository that
     * produced it.
     *
     * <p>The second half is what makes the repository firewall work through a
     * group (osTicket #155155). A group owns no assets and no components: the
     * artifact behind {@code /repository/my-group/…} physically lives in one of
     * the members, and so do its {@code assets} row, its component, and the
     * {@code firewall_repository_config} that says whether it may be handed out.
     * A caller that only receives the {@link FormatResponse} cannot look any of
     * that up, which is precisely how group downloads bypassed enforcement:
     * {@code RepositoryRouter} evaluated the <em>group's</em> id, found no asset
     * and no configuration, and served.
     *
     * @param response what to send to the client
     * @param servedBy the member that resolved the artifact, or {@code null} when
     *     no single member did — a 404, or merged metadata, which is assembled
     *     from every member at once and belongs to none of them. Metadata carries
     *     no component, so the firewall has nothing to say about it either way.
     */
    public record GroupResponse(FormatResponse response, RepositoryConfig servedBy) {

        /** An answer that belongs to the group itself rather than to one member. */
        static GroupResponse ofGroup(FormatResponse response) {
            return new GroupResponse(response, null);
        }
    }

    /**
     * Handles GET requests for group repositories.
     * <p>
     * For artifact paths: asks the members in order until one has it.
     * For metadata paths: fetches from all members and merges the results, or, for formats
     * that do not merge, returns the document of the first member that has it.
     * For checksum files of metadata: computes checksum from the merged metadata content.
     * <p>
     * A member that does not have the path and a proxy that cannot answer (its upstream is
     * down or times out) are both passed over. They differ in what the client is told if
     * nobody has it: 404 if every member could be asked, 502 otherwise. Build tools remember
     * a 404, and "we could not find out" must not be remembered as "does not exist".
     * <p>
     * A proxy whose upstream takes long to answer is passed over as well, but not given up:
     * if no other member has the path, it is asked again and gets all the time it needs.
     */
    public GroupResponse handleGet(RepositoryConfig groupRepo, String path, HttpServletRequest request) {
        FormatPlugin plugin = formatRegistry.getPlugin(groupRepo.format());
        FormatRequestHandler handler = plugin.getRequestHandler();
        if (handler.isAnsweredByGroup(path)) {
            return GroupResponse.ofGroup(handler.handleGroupGet(groupRepo, path, request));
        }

        List<RepositoryConfig> members = groupMemberResolver.resolveMembers(groupRepo).stream()
                .map(member -> asShownToCaller(groupRepo, member))
                .toList();
        if (members.isEmpty()) {
            return GroupResponse.ofGroup(handler.refusal(
                    path, new NotFoundResponse("Group '%s' has no online members".formatted(groupRepo.name()))));
        }

        // Check if this is a checksum request for a metadata file (e.g. maven-metadata.xml.sha1)
        String metadataChecksumExt = getMetadataChecksumExtension(path, handler);

        // To a proxy whose routing rule keeps the path back, it does not exist. For a checksum it is
        // the document that counts.
        String routedPath = metadataChecksumExt == null
                ? path
                : path.substring(0, path.length() - metadataChecksumExt.length());
        members = members.stream()
                .filter(member -> routingRules.refusedBy(member, handler, routedPath).isEmpty())
                .toList();
        if (members.isEmpty()) {
            return GroupResponse.ofGroup(nobodyHasIt(handler, groupRepo, path, request, List.of()));
        }

        if (handler.isMetadataPath(path)) {
            return GroupResponse.ofGroup(handler.isFirstHitMetadata(path)
                    ? firstMetadata(groupRepo, path, request, members, handler)
                    : handleMetadataGet(groupRepo, path, request, members, handler));
        }

        if (metadataChecksumExt != null) {
            return GroupResponse.ofGroup(handleMetadataChecksumGet(
                    groupRepo, path, metadataChecksumExt, request, members, handler));
        }

        return handleArtifactGet(groupRepo, path, request, members, handler);
    }

    /**
     * Handles PUT requests for group repositories by delegating to the writable member.
     */
    public FormatResponse handlePut(RepositoryConfig groupRepo, String path, HttpServletRequest request) {
        return handlePutVia(groupRepo, path, request).response();
    }

    /**
     * The same, saying which member stored it.
     *
     * <p>The firewall needs to know: an upload published through a group lands in
     * exactly one member, and that member's mode, policy and fail mode are what
     * govern it — the same rule the GET path already follows. It is also the
     * repository a refused upload has to be retracted from, and retracting from
     * the group would delete nothing (osTicket #155155).
     */
    public GroupResponse handlePutVia(
            RepositoryConfig groupRepo, String path, HttpServletRequest request) {

        Optional<RepositoryConfig> writableMember = groupMemberResolver.getWritableMember(groupRepo);
        if (writableMember.isEmpty()) {
            return GroupResponse.ofGroup(formatRegistry.getPlugin(groupRepo.format()).getRequestHandler().refusal(
                    path, new ErrorResponse(
                            405, "Group repository '%s' has no writable member".formatted(groupRepo.name()))));
        }

        RepositoryConfig member =
                UploadPermission.apply(request, asShownToCaller(groupRepo, writableMember.get()));
        if (member.replacingDenied()) {
            // It is the permission on the group that is missing, so that is what a refusal names.
            member = member.hiddenBehind(groupRepo.name());
        }
        FormatPlugin plugin = formatRegistry.getPlugin(member.format());
        FormatRequestHandler handler = plugin.getRequestHandler();
        return new GroupResponse(handler.handleHostedPut(member, hostedPaths.of(member, path), request), member);
    }

    /**
     * First member that has the artifact wins — and it wins <em>outright</em>.
     *
     * <p>The search passes over members that do not have the artifact and members
     * that cannot be asked. It stops at everything else, and the firewall verdict is
     * taken on that member afterwards. So a member whose policy denies the artifact
     * denies the download; the search does not carry on to a member that would
     * have served it. Anything else would make the group a bypass: an operator
     * could quarantine a proxy and still get the same component through the group
     * that contains it, which is the one outcome this whole feature exists to
     * prevent. The same holds for a proxy's blacklist, whose 403 ends the search here.
     */
    private GroupResponse handleArtifactGet(
            RepositoryConfig groupRepo,
            String path,
            HttpServletRequest request,
            List<RepositoryConfig> members,
            FormatRequestHandler handler) {
        List<RepositoryConfig> failedMembers = new ArrayList<>();
        Optional<GroupResponse> answer = search(groupRepo, path, request, members, handler, failedMembers);
        answer.ifPresent(found -> log.debug(
                "Group '{}': artifact '{}' found in member '{}'", groupRepo.name(), path, found.servedBy().name()));
        return answer.orElseGet(() -> GroupResponse.ofGroup(nobodyHasIt(handler, groupRepo, path, request, failedMembers)));
    }

    /**
     * Asks the members in order until one answers.
     *
     * @param failedMembers receives the proxies that could not be asked
     */
    private Optional<GroupResponse> search(
            RepositoryConfig groupRepo,
            String path,
            HttpServletRequest request,
            List<RepositoryConfig> members,
            FormatRequestHandler handler,
            List<RepositoryConfig> failedMembers) {
        List<RepositoryConfig> slowMembers = new ArrayList<>();
        // Docker gives a push up after 30 seconds, as long as a proxy may take to answer.
        boolean neverWait = handler.isDispensable(path) || isBeforeUpload(groupRepo, path, request, handler);
        for (RepositoryConfig member : members) {
            boolean last = member == members.getLast() && !neverWait;
            Attempt<FormatResponse> attempt = last
                    ? new Attempt<>(dispatchGet(handler, member, path, request), false)
                    : dispatchHurriedGet(handler, member, path, request);
            if (isTooSlow(attempt)) {
                slowMembers.add(member);
                failedMembers.add(member);
            } else if (isAnswer(attempt.result(), member, failedMembers)) {
                return Optional.of(new GroupResponse(attempt.result(), member));
            }
        }
        if (neverWait) {
            return Optional.empty();
        }
        // Nobody else has it, so there is nothing left that waiting would hold up.
        for (RepositoryConfig member : slowMembers) {
            failedMembers.remove(member);
            FormatResponse memberResponse = dispatchGet(handler, member, path, request);
            if (isAnswer(memberResponse, member, failedMembers)) {
                return Optional.of(new GroupResponse(memberResponse, member));
            }
        }
        return Optional.empty();
    }

    /** Metadata of a format that does not merge: same search as for artifacts. */
    private FormatResponse firstMetadata(
            RepositoryConfig groupRepo,
            String path,
            HttpServletRequest request,
            List<RepositoryConfig> members,
            FormatRequestHandler handler) {
        List<RepositoryConfig> failedMembers = new ArrayList<>();
        return search(groupRepo, path, request, members, handler, failedMembers)
                .map(found -> markIncomplete(groupRepo, path, found.response(), failedMembers))
                .orElseGet(() -> nobodyHasIt(handler, groupRepo, path, request, failedMembers));
    }

    private FormatResponse handleMetadataGet(
            RepositoryConfig groupRepo,
            String path,
            HttpServletRequest request,
            List<RepositoryConfig> members,
            FormatRequestHandler handler) {
        List<FormatResponse> memberResponses = new ArrayList<>();
        List<RepositoryConfig> failedMembers = new ArrayList<>();
        FormatResponse result = null;
        try {
            List<RepositoryConfig> slowMembers = new ArrayList<>();
            FormatResponse firstAnswer = null;
            for (RepositoryConfig member : members) {
                Attempt<FormatResponse> attempt = members.size() > 1
                        ? dispatchHurriedGet(handler, member, path, request)
                        : new Attempt<>(dispatchGet(handler, member, path, request), false);
                if (isTooSlow(attempt)) {
                    slowMembers.add(member);
                    failedMembers.add(member);
                    continue;
                }
                FormatResponse memberResponse = attempt.result();
                memberResponses.add(memberResponse);
                if (memberResponse.isServerError()) {
                    failedMembers.add(member);
                } else if (!memberResponse.isNotFound() && firstAnswer == null) {
                    firstAnswer = memberResponse;
                }
            }
            if (firstAnswer == null) {
                // Nobody else has it, so there is nothing left that waiting would hold up.
                for (RepositoryConfig member : slowMembers) {
                    FormatResponse memberResponse = dispatchGet(handler, member, path, request);
                    memberResponses.add(memberResponse);
                    if (!memberResponse.isServerError()) {
                        failedMembers.remove(member);
                    }
                    if (!memberResponse.isServerError() && !memberResponse.isNotFound() && firstAnswer == null) {
                        firstAnswer = memberResponse;
                    }
                }
            }

            // Not every path can be merged; then the first answer stands.
            result = handler.mergeMetadata(groupRepo, path, memberResponses).orElse(firstAnswer);
            return result == null
                    ? nobodyHasIt(handler, groupRepo, path, request, failedMembers)
                    : markIncomplete(groupRepo, path, result, failedMembers);
        } finally {
            for (FormatResponse memberResponse : memberResponses) {
                if (memberResponse != result) {
                    closeContent(memberResponse);
                }
            }
        }
    }

    /**
     * Whether the search ends with this response. If it does not because the member
     * failed, the member is noted in {@code failedMembers}.
     *
     * <p>Only proxies are passed over when they fail. A hosted repository has no
     * upstream that could be down: if it fails, it has the artifact and cannot read
     * it. Going on would hand out whatever a public registry offers under the same
     * name, so that error is the answer.
     */
    private static boolean isAnswer(
            FormatResponse response, RepositoryConfig member, List<RepositoryConfig> failedMembers) {
        if (response.isServerError() && member.type() == RepositoryType.PROXY) {
            failedMembers.add(member);
            return false;
        }
        return !response.isNotFound();
    }

    private FormatResponse nobodyHasIt(
            FormatRequestHandler handler,
            RepositoryConfig groupRepo,
            String path,
            HttpServletRequest request,
            List<RepositoryConfig> failedMembers) {
        boolean beforeUpload = !failedMembers.isEmpty() && isBeforeUpload(groupRepo, path, request, handler);
        if (beforeUpload) {
            log.info("Group '{}': '{}' is not in the repository an upload would go to. These members could not be "
                    + "asked, which does not hold the upload up: {}", groupRepo.name(), path, names(failedMembers));
        }
        if (failedMembers.isEmpty() || beforeUpload || handler.isDispensable(path)) {
            return handler.refusal(path, new NotFoundResponse(
                    "'%s' not found in any member of group '%s'".formatted(path, groupRepo.name())));
        }
        log.warn("Group '{}': '{}' not found, but these members could not be asked: {}",
                groupRepo.name(), path, names(failedMembers));
        return handler.refusal(path, ErrorResponseWithHeaders.readable(502,
                "'%s' not found in group '%s', but these members could not be asked: %s"
                        .formatted(path, groupRepo.name(), namesForCaller(failedMembers))));
    }

    /**
     * Whether the client only wants to know if it has to upload this. What decides then is whether
     * the writable member has it, and that is known. The answer from a proxy would save an upload
     * at best. Not for a caller who may not upload: their question can only be a download.
     */
    private boolean isBeforeUpload(
            RepositoryConfig groupRepo, String path, HttpServletRequest request, FormatRequestHandler handler) {
        return handler.asksBeforeUpload(path, request)
                && groupMemberResolver.getWritableMember(groupRepo).isPresent()
                && caller.mayPublish(groupRepo.name());
    }

    /** The member itself, or a stand-in with the name of the group if the caller may not know it. */
    private RepositoryConfig asShownToCaller(RepositoryConfig groupRepo, RepositoryConfig member) {
        return caller.mayKnow(member.name()) ? member : member.hiddenBehind(groupRepo.name());
    }

    private static List<String> names(List<RepositoryConfig> members) {
        return members.stream().map(RepositoryConfig::name).toList();
    }

    /** For example "npm-proxy, 1 more", or "2 members" if the caller may know none of them. */
    private static String namesForCaller(List<RepositoryConfig> members) {
        List<String> known = names(members.stream().filter(member -> !member.isHidden()).toList());
        int others = members.size() - known.size();
        if (known.isEmpty()) {
            return others == 1 ? "1 member" : others + " members";
        }
        return String.join(", ", known) + (others == 0 ? "" : ", " + others + " more");
    }

    /**
     * Metadata put together while a member was missing is still served: a snapshot
     * of an internal library has to resolve even when Maven Central is down. But it
     * may lack versions, or come from a member further down the list than usual, so
     * no cache on the way to the client may keep it, and whoever looks at the
     * response can see which members are missing.
     */
    private static FormatResponse markIncomplete(
            RepositoryConfig groupRepo, String path, FormatResponse response, List<RepositoryConfig> failedMembers) {
        if (failedMembers.isEmpty() || !(response instanceof ContentResponse content)) {
            return response;
        }
        log.warn("Group '{}': metadata '{}' is incomplete, these members could not be asked: {}",
                groupRepo.name(), path, names(failedMembers));
        Map<String, String> headers = new HashMap<>(content.headers());
        headers.put("Cache-Control", "no-store");
        headers.put(INCOMPLETE_HEADER, namesForCaller(failedMembers));
        return new ContentResponse(
                content.content(), content.contentType(), content.contentLength(), headers, content.checksums());
    }

    /**
     * Handles checksum requests (e.g. maven-metadata.xml.sha1) for group metadata.
     * Fetches the merged metadata from all members, then computes the checksum from the actual merged content
     * instead of returning a stale checksum from the database.
     */
    private FormatResponse handleMetadataChecksumGet(
            RepositoryConfig groupRepo,
            String checksumPath,
            String checksumExtension,
            HttpServletRequest request,
            List<RepositoryConfig> members,
            FormatRequestHandler handler) {
        // Strip the checksum extension to get the metadata path
        String metadataPath = checksumPath.substring(0, checksumPath.length() - checksumExtension.length());

        // Get the merged metadata content
        FormatResponse metadataResponse = handleMetadataGet(groupRepo, metadataPath, request, members, handler);
        if (!(metadataResponse instanceof ContentResponse content)) {
            return metadataResponse.isNotFound()
                    ? new NotFoundResponse("Metadata not found for checksum: " + checksumPath)
                    : metadataResponse;
        }

        try (InputStream metadata = content.content()) {
            byte[] metadataBytes = metadata.readAllBytes();
            String algorithm = switch (checksumExtension) {
                case ".md5" -> "MD5";
                case ".sha1" -> "SHA-1";
                case ".sha256" -> "SHA-256";
                case ".sha512" -> "SHA-512";
                default -> null;
            };
            if (algorithm == null) {
                return new NotFoundResponse("Unsupported checksum type: " + checksumExtension);
            }

            String checksum = computeChecksum(metadataBytes, algorithm);
            byte[] checksumBytes = checksum.getBytes(StandardCharsets.UTF_8);
            return new ContentResponse(
                    new ByteArrayInputStream(checksumBytes), "text/plain", checksumBytes.length,
                    content.headers(), Map.of());
        } catch (Exception e) {
            log.error("Failed to compute checksum for group metadata: {}", checksumPath, e);
            return new ErrorResponse(500, "Failed to compute checksum");
        }
    }

    /**
     * Returns the checksum extension if the path is a checksum file for a metadata path, or null otherwise.
     */
    private String getMetadataChecksumExtension(String path, FormatRequestHandler handler) {
        for (String ext : CHECKSUM_EXTENSIONS) {
            if (path.endsWith(ext)) {
                String basePath = path.substring(0, path.length() - ext.length());
                if (handler.isMetadataPath(basePath)) {
                    return ext;
                }
            }
        }
        return null;
    }

    private String computeChecksum(byte[] data, String algorithm) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance(algorithm);
        byte[] hash = digest.digest(data);
        return HexFormat.of().formatHex(hash);
    }

    private FormatResponse dispatchGet(
            FormatRequestHandler handler, RepositoryConfig member, String path, HttpServletRequest request) {
        return switch (member.type()) {
            case HOSTED -> handler.handleHostedGet(member, hostedPaths.of(member, path), request);
            case PROXY -> askProxy(handler, member, path, request);
            case GROUP -> handler.handleGroupGet(member, path, request);
        };
    }

    /** Asks a member while others are still waiting to be asked, see {@link UpstreamPatience}. */
    private Attempt<FormatResponse> dispatchHurriedGet(
            FormatRequestHandler handler, RepositoryConfig member, String path, HttpServletRequest request) {
        return member.type() == RepositoryType.PROXY && waitPerProxy.isPositive()
                ? UpstreamPatience.limitedTo(waitPerProxy, () -> dispatchGet(handler, member, path, request))
                : new Attempt<>(dispatchGet(handler, member, path, request), false);
    }

    /** A proxy that stopped waiting but had an expired copy to serve has answered. */
    private static boolean isTooSlow(Attempt<FormatResponse> attempt) {
        return attempt.ranOut() && (attempt.result().isServerError() || attempt.result().isNotFound());
    }

    /** A proxy that fails on our side (say, its blob store is full) counts as failed like one whose upstream is down. */
    private static FormatResponse askProxy(
            FormatRequestHandler handler, RepositoryConfig member, String path, HttpServletRequest request) {
        try {
            return handler.handleProxyGet(member, path, request);
        } catch (RuntimeException e) {
            log.error("Proxy repository '{}' failed to answer for '{}'", member.name(), path, e);
            return new ErrorResponse(500, "Repository '%s' failed to answer".formatted(member.displayName()));
        }
    }

    private static void closeContent(FormatResponse response) {
        if (response instanceof ContentResponse content && content.content() != null) {
            try {
                content.content().close();
            } catch (IOException e) {
                log.debug("Failed to close the content of a member response: {}", e.getMessage());
            }
        }
    }
}
