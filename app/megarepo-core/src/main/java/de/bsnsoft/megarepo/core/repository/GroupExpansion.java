package de.bsnsoft.megarepo.core.repository;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Which repositories a group answers from. In one place, because the code that serves a group
 * and the code that shows what is in it have to agree.
 */
public final class GroupExpansion {

    private GroupExpansion() {}

    /** What the expansion has to know about repositories, whatever class represents them. */
    public interface Repositories<R> {

        UUID id(R repository);

        boolean isOnline(R repository);

        boolean isGroup(R repository);

        /** The configured members of a group, in their order. */
        List<R> members(R group);
    }

    /**
     * The repositories a group answers from, in the order they are asked: hosted
     * and proxy repositories only, without offline members.
     *
     * <p>A member that is itself a group is replaced by its own members, at its
     * position in the list. A repository that is reachable twice is asked once, at
     * its first position. A group that contains itself, directly or through others,
     * contributes nothing at the inner occurrence, so the search always ends.
     */
    public static <R> List<R> expand(R group, Repositories<R> repositories) {
        Map<UUID, R> found = new LinkedHashMap<>();
        expand(group, repositories, new HashSet<>(), found);
        return List.copyOf(found.values());
    }

    private static <R> void expand(R group, Repositories<R> repositories, Set<UUID> expandedGroups, Map<UUID, R> found) {
        if (!expandedGroups.add(repositories.id(group))) {
            return;
        }
        for (R member : repositories.members(group)) {
            if (!repositories.isOnline(member)) {
                continue;
            }
            if (repositories.isGroup(member)) {
                expand(member, repositories, expandedGroups, found);
            } else {
                found.putIfAbsent(repositories.id(member), member);
            }
        }
    }
}
