package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.repository.GroupExpansion;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.security.CallerPermissions;
import de.bsnsoft.megarepo.core.security.PrivilegeEvaluator;
import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.database.entity.GroupMemberEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.GroupMemberJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.security.auth.GuestAuthenticationToken;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What the current caller may do, for code behind the filter chain that has to know.
 *
 * <p>Whether a request is allowed is decided by the chain, see {@link RepositoryAuthorization}.
 * Two things it cannot decide, because they are not in the address of the request: which of
 * many repositories may appear in a list, and what a request body asks for.
 */
@Component
public class RepositoryAccess implements CallerPermissions {

    private final AccessData accessData;
    private final PrivilegeEvaluator privileges;
    private final RepositoryJpaRepository repositoryRepository;
    private final GroupMemberJpaRepository groupMemberRepository;

    public RepositoryAccess(
            AccessData accessData,
            PrivilegeEvaluator privileges,
            RepositoryJpaRepository repositoryRepository,
            GroupMemberJpaRepository groupMemberRepository) {
        this.accessData = accessData;
        this.privileges = privileges;
        this.repositoryRepository = repositoryRepository;
        this.groupMemberRepository = groupMemberRepository;
    }

    /** Whether the caller may do this with the content of a repository. */
    public boolean mayUse(RepositoryAction action, String format, String repositoryName) {
        return !accessData.permissionsEnforced()
                || has(callerRoles(), PrivilegeType.REPOSITORY_VIEW, action, format, repositoryName);
    }

    /**
     * Whether the caller may do this with a repository itself. While permissions are not
     * enforced, only administrators may delete one, and every account may do the rest.
     */
    public boolean mayManage(RepositoryAction action, String format, String repositoryName) {
        Set<String> roles = callerRoles();
        return accessData.permissionsEnforced()
                ? has(roles, PrivilegeType.REPOSITORY_ADMIN, action, format, repositoryName)
                : action != RepositoryAction.DELETE || roles.contains(PrivilegeEvaluatorImpl.ADMIN_ROLE);
    }

    /** Whether the caller may delete single artifacts through the management API. */
    public boolean mayDeleteArtifacts(String format, String repositoryName) {
        Set<String> roles = callerRoles();
        return accessData.permissionsEnforced()
                ? has(roles, PrivilegeType.REPOSITORY_VIEW, RepositoryAction.DELETE, format, repositoryName)
                : roles.contains(PrivilegeEvaluatorImpl.ADMIN_ROLE);
    }

    /** Whether there is any repository the caller could create. */
    public boolean mayCreateRepositories() {
        return !accessData.permissionsEnforced()
                || privileges.hasPermissionSomewhere(
                        callerRoles(), PrivilegeType.REPOSITORY_ADMIN, RepositoryAction.ADD);
    }

    @Override
    public boolean mayKnow(String repositoryName) {
        if (seesEverything()) {
            return true;
        }
        Set<String> roles = callerRoles();
        String format = accessData.formatOf(repositoryName).orElse(null);
        return sees(roles, format, repositoryName)
                || has(roles, PrivilegeType.REPOSITORY_ADMIN, RepositoryAction.READ, format, repositoryName)
                || has(roles, PrivilegeType.REPOSITORY_ADMIN, RepositoryAction.EDIT, format, repositoryName);
    }

    @Override
    public boolean mayPublish(String repositoryName) {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller == null
                || caller instanceof GuestAuthenticationToken
                || caller instanceof AnonymousAuthenticationToken) {
            return false;
        }
        String format = accessData.permissionsEnforced() ? accessData.formatOf(repositoryName).orElse(null) : null;
        return mayUse(RepositoryAction.ADD, format, repositoryName)
                || mayUse(RepositoryAction.EDIT, format, repositoryName);
    }

    /** Whether the caller may see everything there is, names of repositories included. */
    public boolean seesEverything() {
        return !accessData.permissionsEnforced() || callerRoles().contains(PrivilegeEvaluatorImpl.ADMIN_ROLE);
    }

    /**
     * Refuses a repository the caller may not create. The chain has only made sure that
     * there is one they may, name and format are in the body.
     */
    public void requireMayCreate(String format, String repositoryName) {
        if (!mayManage(RepositoryAction.ADD, format, repositoryName)) {
            throw new RepositoryAccessDeniedException("Creating the %s repository '%s' needs the permission 'add' for "
                    .formatted(format, repositoryName) + "repository settings");
        }
    }

    /**
     * Refuses to put a repository into a group that the caller may not read themselves. Whoever
     * may read the group reads its members, so the group would be a way around their roles.
     */
    public void requireMayGroup(String memberName) {
        String format = accessData.permissionsEnforced() ? accessData.formatOf(memberName).orElse(null) : null;
        if (!mayUse(RepositoryAction.READ, format, memberName)
                && !mayManage(RepositoryAction.EDIT, format, memberName)) {
            throw new RepositoryAccessDeniedException(
                    "You may not read the repository '%s', so you cannot use it in a group".formatted(memberName));
        }
    }

    /**
     * Refuses to let a group pass uploads on to a repository the caller may not publish to
     * themselves, for the same reason. The permission on the group covers replacing as well.
     */
    public void requireMayUploadThroughGroup(String writableMember) {
        String format = accessData.permissionsEnforced() ? accessData.formatOf(writableMember).orElse(null) : null;
        boolean mayPublish = mayUse(RepositoryAction.ADD, format, writableMember)
                && mayUse(RepositoryAction.EDIT, format, writableMember);
        if (!mayPublish && !mayManage(RepositoryAction.EDIT, format, writableMember)) {
            throw new RepositoryAccessDeniedException(
                    "You may not publish to the repository '%s', so you cannot make it the writable member of a group"
                            .formatted(writableMember));
        }
    }

    /** What the caller may see, for a list or a search. Ask once per request. */
    public Visibility visibility() {
        if (seesEverything()) {
            return new Visibility(null);
        }
        Set<String> roles = callerRoles();
        Map<UUID, RepositoryEntity> all = repositoryRepository.findAll().stream()
                .collect(Collectors.toMap(RepositoryEntity::getId, Function.identity()));
        Map<UUID, List<UUID>> members = groupMemberRepository.findAll().stream()
                .collect(Collectors.groupingBy(
                        GroupMemberEntity::getGroupRepoId,
                        Collectors.mapping(GroupMemberEntity::getMemberRepoId, Collectors.toList())));

        List<RepositoryEntity> readable = all.values().stream()
                .filter(repo -> sees(roles, repo.getFormat(), repo.getName()))
                .sorted(Comparator.comparing(RepositoryEntity::getName))
                .toList();
        var repositories = new StoredRepositories(all, members);
        Map<UUID, RepositoryEntity> shownAs = new HashMap<>();
        // What a group does not deliver is not shown as its content either.
        readable.stream()
                .filter(repo -> repositories.isGroup(repo) && repo.isOnline())
                .forEach(group -> GroupExpansion.expand(group, repositories)
                        .forEach(member -> shownAs.putIfAbsent(member.getId(), group)));
        readable.forEach(repo -> shownAs.put(repo.getId(), repo));
        return new Visibility(shownAs);
    }

    /** Whether these roles find a repository: browse and read both do, as in Nexus. */
    boolean sees(Set<String> roles, String format, String repositoryName) {
        return has(roles, PrivilegeType.REPOSITORY_VIEW, RepositoryAction.BROWSE, format, repositoryName)
                || has(roles, PrivilegeType.REPOSITORY_VIEW, RepositoryAction.READ, format, repositoryName);
    }

    private boolean has(
            Set<String> roles, PrivilegeType type, RepositoryAction action, String format, String repositoryName) {
        return privileges.hasPermission(roles, type, action, format, repositoryName);
    }

    private static Set<String> callerRoles() {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        return caller == null ? Set.of() : RepositoryAuthorization.rolesOf(caller);
    }

    /** All repositories and memberships, read once for all groups. */
    private record StoredRepositories(Map<UUID, RepositoryEntity> all, Map<UUID, List<UUID>> memberIds)
            implements GroupExpansion.Repositories<RepositoryEntity> {

        @Override
        public UUID id(RepositoryEntity repository) {
            return repository.getId();
        }

        @Override
        public boolean isOnline(RepositoryEntity repository) {
            return repository.isOnline();
        }

        @Override
        public boolean isGroup(RepositoryEntity repository) {
            return RepositoryType.GROUP.name().equals(repository.getType());
        }

        @Override
        public List<RepositoryEntity> members(RepositoryEntity group) {
            return memberIds.getOrDefault(group.getId(), List.of()).stream()
                    .map(all::get)
                    .filter(Objects::nonNull)
                    .toList();
        }
    }

    /**
     * The repositories somebody can see, and under which name.
     *
     * <p>Whoever may read a group may read what its members hold, without having a right to the
     * members (the rule of Nexus). Such content is shown as content of the group: the name of
     * the member would be of no use, and its address would answer 403.
     */
    public static final class Visibility {

        /** {@code null}: everything, each repository as itself. */
        private final Map<UUID, RepositoryEntity> shownAs;

        private Visibility(Map<UUID, RepositoryEntity> shownAs) {
            this.shownAs = shownAs;
        }

        /** The repository, a group that contains it, or nothing if the caller may not see it. */
        public Optional<RepositoryEntity> shownAs(RepositoryEntity repo) {
            return shownAs == null ? Optional.of(repo) : Optional.ofNullable(shownAs.get(repo.getId()));
        }

        /** Whether the repository may be named: it is visible without the detour of a group. */
        public boolean names(RepositoryEntity repo) {
            return shownAs == null
                    || shownAs(repo).filter(shown -> shown.getId().equals(repo.getId())).isPresent();
        }
    }
}
