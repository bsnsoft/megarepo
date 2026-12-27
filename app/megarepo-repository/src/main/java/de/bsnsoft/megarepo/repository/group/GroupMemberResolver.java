package de.bsnsoft.megarepo.repository.group;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class GroupMemberResolver {

    private static final Logger log = LoggerFactory.getLogger(GroupMemberResolver.class);

    private final RepositoryConfigService repositoryConfigService;

    public GroupMemberResolver(RepositoryConfigService repositoryConfigService) {
        this.repositoryConfigService = repositoryConfigService;
    }

    /**
     * The repositories a group answers from, in the order they are asked: hosted
     * and proxy repositories only, without offline members.
     *
     * <p>A member that is itself a group is replaced by its own members, at its
     * position in the list. A repository that is reachable twice is asked once, at
     * its first position. A group that contains itself, directly or through others,
     * contributes nothing at the inner occurrence, so the search always ends.
     *
     * <p>Expanding here rather than asking the inner group for an answer keeps the
     * member that delivered an artifact visible, and that is the one whose firewall
     * configuration governs it.
     */
    public List<RepositoryConfig> resolveMembers(RepositoryConfig groupRepo) {
        Map<UUID, RepositoryConfig> members = new LinkedHashMap<>();
        expand(groupRepo, new HashSet<>(), members);
        return List.copyOf(members.values());
    }

    private void expand(RepositoryConfig group, Set<UUID> expandedGroups, Map<UUID, RepositoryConfig> members) {
        if (!expandedGroups.add(group.id())) {
            log.debug("Group '{}' was already expanded, skipping the repeated occurrence", group.name());
            return;
        }
        for (RepositoryConfig member : repositoryConfigService.getGroupMembers(group.id())) {
            if (!member.online()) {
                log.debug("Skipping offline member '{}' in group '{}'", member.name(), group.name());
            } else if (member.type() == RepositoryType.GROUP) {
                expand(member, expandedGroups, members);
            } else {
                members.putIfAbsent(member.id(), member);
            }
        }
    }

    /**
     * Gets the writable member for a group repository. The writable member is specified
     * in the group attributes as {"group": {"writableMember": "member-name"}}. If that
     * names another group, its writable member is meant, and so on: a group stores
     * nothing itself.
     */
    public Optional<RepositoryConfig> getWritableMember(RepositoryConfig groupRepo) {
        Set<UUID> visitedGroups = new HashSet<>();
        RepositoryConfig current = groupRepo;
        while (visitedGroups.add(current.id())) {
            Optional<RepositoryConfig> writable = configuredWritableMember(current);
            if (writable.isEmpty() || writable.get().type() != RepositoryType.GROUP) {
                return writable;
            }
            current = writable.get();
        }
        log.warn("The writable members of group '{}' refer to each other in a circle", groupRepo.name());
        return Optional.empty();
    }

    private Optional<RepositoryConfig> configuredWritableMember(RepositoryConfig groupRepo) {
        Object groupObj = groupRepo.attributes().get("group");
        if (groupObj instanceof Map<?, ?> groupAttrs) {
            Object writableMemberName = groupAttrs.get("writableMember");
            if (writableMemberName instanceof String name && !name.isBlank()) {
                return repositoryConfigService.getRepository(name);
            }
        }
        return Optional.empty();
    }
}
