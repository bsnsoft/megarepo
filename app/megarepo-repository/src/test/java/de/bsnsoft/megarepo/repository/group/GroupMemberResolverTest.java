package de.bsnsoft.megarepo.repository.group;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupMemberResolverTest {

    @Mock
    private RepositoryConfigService repositoryConfigService;

    private GroupMemberResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new GroupMemberResolver(repositoryConfigService);
    }

    @Test
    void resolveMembers_returnsOrderedMembers() {
        var groupId = UUID.randomUUID();
        var groupRepo = groupRepo(groupId, Map.of());
        var member1 = hostedRepo("member-1", true);
        var member2 = hostedRepo("member-2", true);
        var member3 = proxyRepo("member-3", true);

        when(repositoryConfigService.getGroupMembers(groupId))
                .thenReturn(List.of(member1, member2, member3));

        List<RepositoryConfig> result = resolver.resolveMembers(groupRepo);

        assertEquals(3, result.size());
        assertEquals("member-1", result.get(0).name());
        assertEquals("member-2", result.get(1).name());
        assertEquals("member-3", result.get(2).name());
    }

    @Test
    void resolveMembers_skipsOfflineMembers() {
        var groupId = UUID.randomUUID();
        var groupRepo = groupRepo(groupId, Map.of());
        var member1 = hostedRepo("member-1", true);
        var offlineMember = hostedRepo("member-offline", false);
        var member3 = hostedRepo("member-3", true);

        when(repositoryConfigService.getGroupMembers(groupId))
                .thenReturn(List.of(member1, offlineMember, member3));

        List<RepositoryConfig> result = resolver.resolveMembers(groupRepo);

        assertEquals(2, result.size());
        assertEquals("member-1", result.get(0).name());
        assertEquals("member-3", result.get(1).name());
    }

    @Test
    void resolveMembers_emptyGroup_returnsEmptyList() {
        var groupId = UUID.randomUUID();
        var groupRepo = groupRepo(groupId, Map.of());

        when(repositoryConfigService.getGroupMembers(groupId))
                .thenReturn(List.of());

        List<RepositoryConfig> result = resolver.resolveMembers(groupRepo);

        assertTrue(result.isEmpty());
    }

    @Test
    void getWritableMember_returnsConfiguredMember() {
        var groupId = UUID.randomUUID();
        var attrs = Map.<String, Object>of("group", Map.of("writableMember", "hosted-releases"));
        var groupRepo = groupRepo(groupId, attrs);
        var writableMember = hostedRepo("hosted-releases", true);

        when(repositoryConfigService.getRepository("hosted-releases"))
                .thenReturn(Optional.of(writableMember));

        Optional<RepositoryConfig> result = resolver.getWritableMember(groupRepo);

        assertTrue(result.isPresent());
        assertEquals("hosted-releases", result.get().name());
    }

    @Test
    void getWritableMember_noGroupAttribute_returnsEmpty() {
        var groupId = UUID.randomUUID();
        var groupRepo = groupRepo(groupId, Map.of());

        Optional<RepositoryConfig> result = resolver.getWritableMember(groupRepo);

        assertTrue(result.isEmpty());
    }

    @Test
    void getWritableMember_blankMemberName_returnsEmpty() {
        var groupId = UUID.randomUUID();
        var attrs = Map.<String, Object>of("group", Map.of("writableMember", "  "));
        var groupRepo = groupRepo(groupId, attrs);

        Optional<RepositoryConfig> result = resolver.getWritableMember(groupRepo);

        assertTrue(result.isEmpty());
    }

    @Test
    void resolveMembers_expandsNestedGroupsInPlace() {
        var outer = group("outer");
        var inner = group("inner");
        var first = hostedRepo("first", true);
        var nested = hostedRepo("nested", true);
        var nestedProxy = proxyRepo("nested-proxy", true);
        var last = proxyRepo("last", true);
        members(outer, first, inner, last);
        members(inner, nested, nestedProxy);

        assertEquals(List.of(first, nested, nestedProxy, last), resolver.resolveMembers(outer));
    }

    @Test
    void resolveMembers_asksARepositoryReachableTwiceOnlyOnce() {
        var outer = group("outer");
        var inner = group("inner");
        var shared = hostedRepo("shared", true);
        var other = hostedRepo("other", true);
        members(outer, shared, inner);
        members(inner, other, shared);

        assertEquals(List.of(shared, other), resolver.resolveMembers(outer));
    }

    @Test
    void resolveMembers_endsWhenGroupsContainEachOther() {
        var a = group("a");
        var b = group("b");
        var inA = hostedRepo("in-a", true);
        var inB = hostedRepo("in-b", true);
        members(a, a, b, inA);
        members(b, inB, a);

        assertEquals(List.of(inB, inA), resolver.resolveMembers(a));
        assertEquals(List.of(inB, inA), resolver.resolveMembers(b));
    }

    @Test
    void resolveMembers_skipsAnOfflineNestedGroupWithAllItsMembers() {
        var outer = group("outer");
        var offline = new RepositoryConfig(
                UUID.randomUUID(), "offline", "maven2", RepositoryType.GROUP, false, "default", Map.of());
        var member = hostedRepo("member", true);
        members(outer, offline, member);

        assertEquals(List.of(member), resolver.resolveMembers(outer));
    }

    @Test
    void getWritableMember_followsNestedGroups() {
        var outer = groupRepo(UUID.randomUUID(), Map.of("group", Map.of("writableMember", "inner")));
        var inner = groupRepo(UUID.randomUUID(), Map.of("group", Map.of("writableMember", "releases")));
        var releases = hostedRepo("releases", true);
        when(repositoryConfigService.getRepository("inner")).thenReturn(Optional.of(inner));
        when(repositoryConfigService.getRepository("releases")).thenReturn(Optional.of(releases));

        assertEquals(Optional.of(releases), resolver.getWritableMember(outer));
    }

    @Test
    void getWritableMember_endsWhenGroupsReferToEachOther() {
        var a = groupRepo(UUID.randomUUID(), Map.of("group", Map.of("writableMember", "b")));
        var b = groupRepo(UUID.randomUUID(), Map.of("group", Map.of("writableMember", "a")));
        when(repositoryConfigService.getRepository("a")).thenReturn(Optional.of(a));
        when(repositoryConfigService.getRepository("b")).thenReturn(Optional.of(b));

        assertTrue(resolver.getWritableMember(a).isEmpty());
    }

    private RepositoryConfig group(String name) {
        return new RepositoryConfig(
                UUID.randomUUID(), name, "maven2", RepositoryType.GROUP, true, "default", Map.of());
    }

    private void members(RepositoryConfig group, RepositoryConfig... members) {
        when(repositoryConfigService.getGroupMembers(group.id())).thenReturn(List.of(members));
    }

    private RepositoryConfig groupRepo(UUID id, Map<String, Object> attributes) {
        return new RepositoryConfig(id, "my-group", "maven2", RepositoryType.GROUP, true, "default", attributes);
    }

    private RepositoryConfig hostedRepo(String name, boolean online) {
        return new RepositoryConfig(UUID.randomUUID(), name, "maven2", RepositoryType.HOSTED, online, "default", Map.of());
    }

    private RepositoryConfig proxyRepo(String name, boolean online) {
        return new RepositoryConfig(UUID.randomUUID(), name, "maven2", RepositoryType.PROXY, online, "default", Map.of());
    }
}
