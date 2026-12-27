package de.bsnsoft.megarepo.repository.group;

import de.bsnsoft.megarepo.core.repository.GroupExpansion;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashSet;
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
     * and proxy repositories only, see {@link GroupExpansion#expand}.
     *
     * <p>Expanding nested groups here rather than asking the inner group for an answer
     * keeps the member that delivered an artifact visible, and that is the one whose
     * firewall configuration governs it.
     */
    public List<RepositoryConfig> resolveMembers(RepositoryConfig groupRepo) {
        return GroupExpansion.expand(groupRepo, new GroupExpansion.Repositories<>() {
            @Override
            public UUID id(RepositoryConfig repository) {
                return repository.id();
            }

            @Override
            public boolean isOnline(RepositoryConfig repository) {
                return repository.online();
            }

            @Override
            public boolean isGroup(RepositoryConfig repository) {
                return repository.type() == RepositoryType.GROUP;
            }

            @Override
            public List<RepositoryConfig> members(RepositoryConfig group) {
                List<RepositoryConfig> members = repositoryConfigService.getGroupMembers(group.id());
                members.stream()
                        .filter(member -> !member.online())
                        .forEach(member -> log.debug(
                                "Skipping offline member '{}' in group '{}'", member.name(), group.name()));
                return members;
            }
        });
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
