package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.database.entity.LdapServerEntity;
import de.bsnsoft.megarepo.database.repository.LdapServerJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.naming.CommunicationException;
import javax.naming.Name;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.NoPermissionException;
import javax.naming.PartialResultException;
import javax.naming.ServiceUnavailableException;
import javax.naming.SizeLimitExceededException;
import javax.naming.TimeLimitExceededException;
import javax.naming.directory.Attributes;
import javax.naming.directory.BasicAttribute;
import javax.naming.directory.BasicAttributes;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.LdapName;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LdapAuthenticationServiceTest {

    @Mock
    private LdapServerJpaRepository ldapServerRepository;

    private final OutboundNetwork network = new OutboundNetwork();
    private LdapAuthenticationService service;

    @BeforeEach
    void setUp() {
        service = new LdapAuthenticationService(ldapServerRepository, network);
    }

    @Test
    void authenticate_returnsEmpty_whenNoServersConfigured() {
        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of());

        Optional<LdapUserInfo> result = service.authenticate("user", "pass");

        assertTrue(result.isEmpty());
    }

    @Test
    void authenticate_returnsEmpty_whenServerConnectionFails() {
        LdapServerEntity server = createTestServer("test-ldap");
        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(server));

        // Real LDAP server won't be available, so connection will fail
        Optional<LdapUserInfo> result = service.authenticate("user", "pass");

        assertTrue(result.isEmpty());
    }

    @Test
    void authenticate_triesMultipleServers_whenFirstFails() {
        LdapServerEntity server1 = createTestServer("ldap-1");
        server1.setSortOrder(1);
        LdapServerEntity server2 = createTestServer("ldap-2");
        server2.setSortOrder(2);

        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(server1, server2));

        // Both will fail since no real LDAP servers are running
        Optional<LdapUserInfo> result = service.authenticate("testuser", "password");

        assertTrue(result.isEmpty());
    }

    /**
     * The directory here behaves like Active Directory does by default: it answers a
     * bind with a DN and an empty password with success.
     */
    @Test
    @SuppressWarnings("unchecked")
    void authenticate_rejectsEmptyPassword_evenIfTheDirectoryAcceptsIt() throws Exception {
        try (AcceptingDirectory directory = new AcceptingDirectory()) {
            LdapServerEntity server = createTestServer("test-ldap");
            server.setHostname("127.0.0.1");
            server.setPort(directory.port());
            server.setLdapGroupsAsRoles(false);
            lenient().when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(server));

            // The search runs on a mocked context, the password bind over the socket.
            SearchResult entry = mock(SearchResult.class);
            lenient().when(entry.getNameInNamespace()).thenReturn("uid=jdoe,ou=users,dc=example,dc=com");
            LdapContext searchContext = mock(LdapContext.class);
            lenient().when(searchContext.search(any(Name.class), anyString(), any(SearchControls.class)))
                    .thenAnswer(call -> {
                        NamingEnumeration<SearchResult> results = mock(NamingEnumeration.class);
                        when(results.hasMore()).thenReturn(true);
                        when(results.next()).thenReturn(entry);
                        return results;
                    });
            lenient().when(searchContext.getAttributes(any(Name.class), any(String[].class)))
                    .thenReturn(new BasicAttributes());
            LdapAuthenticationService spied = spy(service);
            lenient().doReturn(searchContext).when(spied).createContext(server);

            assertTrue(spied.authenticate("jdoe", "").isEmpty());
            assertTrue(spied.authenticate("jdoe", null).isEmpty());
            assertEquals(0, directory.binds());

            // Same directory, same user, a real password: the setup does authenticate.
            assertTrue(spied.authenticate("jdoe", "secret").isPresent());
            assertEquals(1, directory.binds());
        }
    }

    @Test
    void verify_saysWhyTheConnectionFails() {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setHostname("ldap.invalid");

        LdapAuthenticationService.Verification result = service.verify(server);

        assertFalse(result.success());
        assertTrue(result.message().startsWith("Cannot connect or log in: "), result.message());
    }

    @Test
    void verify_looksForAUser() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setUserBaseDn(" ");
        LdapContext context = mock(LdapContext.class);
        when(context.search(eq(new LdapName("dc=example,dc=com")), eq("(&(objectClass=inetOrgPerson)(uid=*))"),
                any(SearchControls.class))).thenAnswer(call -> results(null));
        LdapAuthenticationService spied = spy(service);
        lenient().doReturn(context).when(spied).createContext(server);

        LdapAuthenticationService.Verification result = spied.verify(server);

        assertFalse(result.success());
        assertTrue(result.message().contains("no user in 'dc=example,dc=com'"), result.message());
    }

    @Test
    void buildEnvironment_setsCorrectProperties_forSimpleAuth() {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setAuthScheme("simple");
        server.setAuthUsername("cn=admin,dc=example,dc=com");
        server.setAuthPassword("secret");

        Hashtable<String, String> env = service.buildEnvironment(server);

        assertEquals("com.sun.jndi.ldap.LdapCtxFactory", env.get("java.naming.factory.initial"));
        assertEquals("ldap://ldap.example.com:389", env.get("java.naming.provider.url"));
        assertEquals("simple", env.get("java.naming.security.authentication"));
        assertEquals("cn=admin,dc=example,dc=com", env.get("java.naming.security.principal"));
        assertEquals("secret", env.get("java.naming.security.credentials"));
    }

    @Test
    void buildEnvironment_setsAnonymousAuth() {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setAuthScheme("anonymous");

        Hashtable<String, String> env = service.buildEnvironment(server);

        assertEquals("none", env.get("java.naming.security.authentication"));
    }

    @Test
    void buildEnvironment_enablesSsl_forLdaps() {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setProtocol("ldaps");
        server.setPort(636);

        Hashtable<String, String> env = service.buildEnvironment(server);

        assertEquals("ldaps://ldap.example.com:636", env.get("java.naming.provider.url"));
        assertEquals("ssl", env.get("java.naming.security.protocol"));
    }

    @Test
    void buildEnvironment_setsConnectionTimeout() {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setConnectionTimeout(15);

        Hashtable<String, String> env = service.buildEnvironment(server);

        assertEquals("15000", env.get("com.sun.jndi.ldap.connect.timeout"));
        assertEquals("15000", env.get("com.sun.jndi.ldap.read.timeout"));
    }

    @Test
    void escapeLdapFilter_escapesSpecialCharacters() {
        assertEquals("user\\28test\\29", LdapAuthenticationService.escapeLdapFilter("user(test)"));
        assertEquals("user\\2atest", LdapAuthenticationService.escapeLdapFilter("user*test"));
        assertEquals("user\\5ctest", LdapAuthenticationService.escapeLdapFilter("user\\test"));
        assertEquals("normaluser", LdapAuthenticationService.escapeLdapFilter("normaluser"));
    }

    @Test
    void escapeLdapFilter_returnsNull_forNullInput() {
        assertNull(LdapAuthenticationService.escapeLdapFilter(null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void extractUserInfo_extractsGroupsFromMemberOf() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setLdapGroupsAsRoles(true);
        server.setGroupType("dynamic");

        LdapContext mockCtx = mock(LdapContext.class);

        BasicAttribute memberOfAttr = new BasicAttribute("memberOf");
        memberOfAttr.add("cn=developers,ou=groups,dc=example,dc=com");
        memberOfAttr.add("cn=admins,ou=groups,dc=example,dc=com");

        BasicAttributes attrs = new BasicAttributes();
        attrs.put(new BasicAttribute("uid", "TestUser"));
        attrs.put(new BasicAttribute("cn", "Test User"));
        attrs.put(new BasicAttribute("mail", "test@example.com"));
        attrs.put(memberOfAttr);

        when(mockCtx.getAttributes(any(Name.class), any(String[].class))).thenReturn(attrs);

        LdapUserInfo info = service.extractUserInfo(
                mockCtx, server, "testuser", "uid=testuser,ou=users,dc=example,dc=com");

        assertEquals(List.of("TestUser"), info.names(), "as the directory writes it");
        assertEquals("Test User", info.displayName());
        assertEquals("test@example.com", info.email());
        assertTrue(info.groups().contains("developers"));
        assertTrue(info.groups().contains("admins"));
        assertEquals(2, info.groups().size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchForUser_buildsCorrectFilter() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setUserBaseDn("ou=users,dc=example,dc=com");
        server.setUserObjectClass("inetOrgPerson");
        server.setUserIdAttribute("uid");

        LdapContext mockCtx = mock(LdapContext.class);
        NamingEnumeration<SearchResult> mockResults = mock(NamingEnumeration.class);
        when(mockResults.hasMore()).thenReturn(false);
        when(mockCtx.search(eq(new LdapName("ou=users,dc=example,dc=com")), anyString(), any(SearchControls.class)))
                .thenReturn(mockResults);

        String result = service.searchForUser(mockCtx, server, "testuser");

        assertNull(result);
    }

    @SuppressWarnings("unchecked")
    private LdapAuthenticationService directoryWith(LdapServerEntity server, boolean knowsTheAccount) throws NamingException {
        BasicAttribute memberOf = new BasicAttribute("memberOf", "cn=developers,ou=groups,dc=example,dc=com");
        BasicAttributes attributes = new BasicAttributes();
        attributes.put(memberOf);
        attributes.put(new BasicAttribute("uid", "jdoe"));
        SearchResult entry = mock(SearchResult.class);
        lenient().when(entry.getNameInNamespace()).thenReturn("uid=jdoe,ou=users,dc=example,dc=com");
        NamingEnumeration<SearchResult> results = mock(NamingEnumeration.class);
        when(results.hasMore()).thenReturn(knowsTheAccount);
        lenient().when(results.next()).thenReturn(entry);
        LdapContext context = mock(LdapContext.class);
        when(context.search(any(Name.class), anyString(), any(SearchControls.class))).thenReturn(results);
        lenient().when(context.getAttributes(any(Name.class), any(String[].class))).thenReturn(attributes);
        LdapAuthenticationService spied = spy(service);
        lenient().doReturn(context).when(spied).createContext(server);
        return spied;
    }

    @Test
    void lookUp_findsAnAccountAndItsGroupsWithoutAPassword() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(server));

        var entry = new LdapUserInfo("uid=jdoe,ou=users,dc=example,dc=com", List.of("jdoe"), "jdoe", "",
                Set.of("developers"), server.getId());
        assertEquals(new LdapAuthenticationService.Standing(entry, Set.of("developers"), server.getId(), false),
                directoryWith(server, true).lookUp("jdoe", server.getId()));
        assertEquals(new LdapAuthenticationService.Standing(null, Set.of(), server.getId(), false),
                directoryWith(server, false).lookUp("jdoe", null));
        server.setLdapGroupsAsRoles(false);
        assertEquals(new LdapAuthenticationService.Standing(null, null, server.getId(), false),
                directoryWith(server, false).lookUp("jdoe", server.getId()));
    }

    /** Different people can have the same name in two directories. */
    @Test
    void lookUp_doesNotGuessWhichServerIsMeant() {
        LdapServerEntity first = createTestServer("first");
        LdapServerEntity second = createTestServer("second");
        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(first, second));

        assertThrows(ServiceUnavailableException.class, () -> service.lookUp("jdoe", null));
        assertThrows(ServiceUnavailableException.class, () -> service.lookUp("jdoe", UUID.randomUUID()));
        assertThrows(NamingException.class, () -> service.lookUp("jdoe", second.getId()), "it cannot be reached");
    }

    // ---- Names of an entry ----

    private static final String JANE = "uid=jdoe,ou=users,dc=example,dc=com";

    private LdapUserInfo entryWith(String dn, Object... names) throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setLdapGroupsAsRoles(false);
        var attribute = new BasicAttribute("UID");
        List.of(names).forEach(attribute::add);
        var attributes = new BasicAttributes(true);
        attributes.put(attribute);
        LdapContext context = mock(LdapContext.class);
        when(context.getAttributes(any(Name.class), any(String[].class))).thenReturn(attributes);
        return service.extractUserInfo(context, server, "typed", dn);
    }

    @Test
    void extractUserInfo_putsTheNamesInAnOrderThatDoesNotChange() throws NamingException {
        assertEquals(List.of("jdoe", "alias", "zoe"), entryWith(JANE, "zoe", "alias", "jdoe").names(), "DN first");
        assertEquals(List.of("a", "b"), entryWith("cn=Doe\\, Jane,dc=example", "b", "a").names());
        assertEquals(List.of("jdoe"), entryWith(JANE, "jdoe", " ", new byte[] {1, 2}).names(), "nothing else is a name");
        assertEquals(List.of(), entryWith(JANE).names());
        assertEquals("typed", entryWith(JANE).displayName());
    }

    /** What a search finds: entries, and then the end or a reason why there is no more. */
    private static NamingEnumeration<SearchResult> results(NamingException end, String... dns) {
        List<String> left = new ArrayList<>(List.of(dns));
        return new NamingEnumeration<>() {
            @Override
            public boolean hasMore() throws NamingException {
                if (left.isEmpty() && end != null) {
                    throw end;
                }
                return !left.isEmpty();
            }

            @Override
            public SearchResult next() {
                var result = new SearchResult(null, null, new BasicAttributes("cn", "group of " + left.getFirst()));
                result.setNameInNamespace(left.removeFirst());
                return result;
            }

            @Override
            public void close() {}

            @Override
            public boolean hasMoreElements() {
                return !left.isEmpty();
            }

            @Override
            public SearchResult nextElement() {
                return next();
            }
        };
    }

    @Test
    void namesOf_tellsWhatFindsThisEntryAloneFromWhatFindsSeveral() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(server));
        String other = "uid=other,ou=users,dc=example,dc=com";
        Map<String, NamingEnumeration<SearchResult>> found = new HashMap<>(Map.of(
                "JDoe", results(null, JANE),
                "nobody", results(null),
                "other", results(null, other),
                "both", results(null, JANE, other),
                "many", results(new SizeLimitExceededException(), JANE),
                "with references", results(new PartialResultException(), JANE),
                "references only", results(new PartialResultException())));
        LdapContext context = mock(LdapContext.class);
        when(context.search(any(Name.class), anyString(), any(SearchControls.class))).thenAnswer(call ->
                found.get(call.<String>getArgument(1).replaceAll(".*uid=([^)]*).*", "$1")));
        LdapAuthenticationService spied = spy(service);
        lenient().doReturn(context).when(spied).createContext(server);
        var jane = new LdapUserInfo(JANE, List.of("jdoe"), "Jane", "", null, server.getId());

        assertEquals(new LdapAuthenticationService.Names(Set.of("JDoe", "with references"), Set.of("both", "many")),
                spied.namesOf(jane, List.copyOf(found.keySet())));

        found.put("broken", results(new CommunicationException()));
        assertThrows(CommunicationException.class, () -> spied.namesOf(jane, List.of("broken")));
        assertEquals(new LdapAuthenticationService.Names(Set.of(), Set.of()), service.namesOf(jane, List.of()));
    }

    @Test
    void searchForGroups_findsThoseOfAllNamesOfTheEntry() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setGroupType("static");
        server.setGroupMemberAttribute("memberUid");
        server.setGroupMemberFormat("${username}");
        var attributes = new BasicAttributes(true);
        var uid = new BasicAttribute("uid", "jdoe");
        uid.add("jane(doe)");
        attributes.put(uid);
        LdapContext context = mock(LdapContext.class);
        when(context.getAttributes(any(Name.class), any(String[].class))).thenReturn(attributes);
        when(context.search(eq(new LdapName("ou=groups,dc=example,dc=com")),
                eq("(&(objectClass=groupOfNames)(|(memberUid=jdoe)(memberUid=jane\\28doe\\29)))"), any(SearchControls.class)))
                .thenReturn(results(null, "cn=devs,ou=groups"));

        assertEquals(Set.of("group of cn=devs,ou=groups"),
                service.extractUserInfo(context, server, "JDOE", JANE).groups());
    }

    // ---- Groups that cannot be read ----

    private static Stream<NamingException> failures() {
        return Stream.of(
                new NamingException("LDAP response read timed out, timeout used: 5000 ms."),
                new CommunicationException("connection reset"),
                new TimeLimitExceededException(),
                new NoPermissionException(),
                new SizeLimitExceededException());
    }

    /** A directory that has one group more than it is able to say, or loses its voice before the first. */
    private LdapAuthenticationService failingAtTheGroups(LdapServerEntity server, NamingException failure, String... groups)
            throws NamingException {
        when(ldapServerRepository.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(server));
        LdapContext context = mock(LdapContext.class);
        when(context.search(eq(new LdapName("ou=users,dc=example,dc=com")), anyString(), any(SearchControls.class)))
                .thenAnswer(call -> results(null, JANE));
        when(context.getAttributes(any(Name.class), any(String[].class))).thenReturn(new BasicAttributes("uid", "jdoe"));
        when(context.search(eq(new LdapName("ou=groups,dc=example,dc=com")), anyString(), any(SearchControls.class)))
                .thenAnswer(call -> results(failure, groups));
        LdapAuthenticationService spied = spy(service);
        lenient().doReturn(context).when(spied).createContext(server);
        return spied;
    }

    @ParameterizedTest
    @MethodSource("failures")
    void groupsThatCannotBeRead_areNoAnswer(NamingException failure) throws Exception {
        try (AcceptingDirectory directory = new AcceptingDirectory()) {
            LdapServerEntity server = createTestServer("test-ldap");
            server.setHostname("127.0.0.1");
            server.setPort(directory.port());
            server.setGroupType("static");
            server.setGroupMemberFormat("${dn}");

            for (String[] before : new String[][] {{}, {"cn=devs,ou=groups"}}) {
                LdapAuthenticationService failing = failingAtTheGroups(server, failure, before);

                assertSame(failure, assertThrows(NamingException.class, () -> failing.lookUp("jdoe", server.getId())));
                assertEquals(Optional.empty(), failing.authenticate("jdoe", "secret"), "a login changes nothing either");
            }
            assertEquals(2, directory.binds(), "the password was right");
        }
    }

    private static BasicAttributes attributes(BasicAttribute... values) {
        var attributes = new BasicAttributes(true);
        List.of(values).forEach(attributes::put);
        return attributes;
    }

    private static BasicAttribute memberOf(String id, String... groups) {
        var attribute = new BasicAttribute(id);
        Stream.of(groups).forEach(group -> attribute.add("cn=" + group + ",ou=groups,dc=example,dc=com"));
        return attribute;
    }

    /** As Active Directory does it with more than 1500 values. */
    @Test
    void moreGroupsThanTheServerListsAtOnce_areAskedForOneAfterTheOther() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        LdapContext context = mock(LdapContext.class);
        when(context.getAttributes(eq(new LdapName(JANE)), any(String[].class))).thenAnswer(call ->
                switch (call.<String[]>getArgument(1)[0]) {
                    case "uid" -> attributes(new BasicAttribute("uid", "jdoe"), memberOf("memberOf"), memberOf("memberOf;range=0-1", "a", "b"));
                    case "memberOf;range=2-*" -> attributes(memberOf("memberOf;Range=2-3", "c", "d"));
                    case "memberOf;range=4-*" -> attributes(memberOf("memberOf;range=4-*", "e"));
                    default -> throw new AssertionError();
                });

        assertEquals(Set.of("a", "b", "c", "d", "e"), service.extractUserInfo(context, server, "jdoe", JANE).groups());
    }

    /** Null leaves the roles as they are. An empty set would take them away. */
    @Test
    void groupsThatTheServerDoesNotGoOnWith_areNotKnown() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        LdapContext context = mock(LdapContext.class);
        for (BasicAttributes rest : List.of(new BasicAttributes(true), attributes(memberOf("memberOf;range=0-1", "a", "b")))) {
            when(context.getAttributes(any(Name.class), any(String[].class)))
                    .thenReturn(attributes(new BasicAttribute("uid", "jdoe"), memberOf("memberOf;range=0-1", "a", "b")), rest);

            assertNull(service.extractUserInfo(context, server, "jdoe", JANE).groups());
        }
    }

    @Test
    void groupNames_areWhatTheyAreCalledAndNotHowADnWritesIt() throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        var groups = new BasicAttribute("memberOf", "CN=Dev\\, Ops,OU=Groups,DC=example,DC=com");
        groups.add("cn=a/b \\\"c\\\" \\+ d,ou=groups");
        groups.add("ou=no cn here,dc=example");
        groups.add("just a name");
        LdapContext context = mock(LdapContext.class);
        when(context.getAttributes(any(Name.class), any(String[].class)))
                .thenReturn(attributes(new BasicAttribute("uid", "jdoe"), groups));

        assertEquals(Set.of("Dev, Ops", "a/b \"c\" + d", "ou=no cn here,dc=example", "just a name"),
                service.extractUserInfo(context, server, "jdoe", JANE).groups());
    }

    /** OpenLDAP says "no results" to somebody who may not see the groups. */
    @ParameterizedTest
    @CsvSource({
        "static, 'ou=groups,dc=example,dc=com', (objectClass=groupOfNames)",
        "dynamic, 'ou=users,dc=example,dc=com', (memberOf=*)"
    })
    void noGroups_countsOnlyIfTheServerShowsAnyAtAll(String type, String base, String anyGroup) throws NamingException {
        LdapServerEntity server = createTestServer("test-ldap");
        server.setGroupType(type);
        server.setGroupMemberFormat("${dn}");
        LdapContext context = mock(LdapContext.class);
        when(context.getAttributes(any(Name.class), any(String[].class))).thenReturn(new BasicAttributes("uid", "jdoe"));
        lenient().when(context.search(any(Name.class), anyString(), any(SearchControls.class))).thenAnswer(call -> results(null));
        when(context.search(eq(new LdapName(base)), eq(anyGroup), any(SearchControls.class)))
                .thenAnswer(call -> results(null, "cn=somebody"));

        assertEquals(Set.of(), service.extractUserInfo(context, server, "jdoe", JANE).groups());

        for (NamingEnumeration<SearchResult> hidden : List.of(results(null), results(new TimeLimitExceededException()))) {
            doReturn(hidden).when(context).search(eq(new LdapName(base)), eq(anyGroup), any(SearchControls.class));
            var fresh = new LdapAuthenticationService(ldapServerRepository, network);
            clearInvocations(context);
            for (int i = 0; i < 3; i++) {
                assertNull(fresh.extractUserInfo(context, server, "jdoe", JANE).groups());
            }
            verify(context, times(1).description("not with every login"))
                    .search(eq(new LdapName(base)), eq(anyGroup), any(SearchControls.class));
        }
    }

    private static LdapServerEntity createTestServer(String name) {
        LdapServerEntity entity = new LdapServerEntity();
        entity.setId(UUID.randomUUID());
        entity.setName(name);
        entity.setSortOrder(1);
        entity.setProtocol("ldap");
        entity.setHostname("ldap.example.com");
        entity.setPort(389);
        entity.setSearchBase("dc=example,dc=com");
        entity.setAuthScheme("simple");
        entity.setAuthUsername("cn=admin,dc=example,dc=com");
        entity.setAuthPassword("adminpassword");
        entity.setConnectionTimeout(30);
        entity.setRetryDelay(300);
        entity.setMaxRetries(3);
        entity.setUserBaseDn("ou=users,dc=example,dc=com");
        entity.setUserSubtree(true);
        entity.setUserObjectClass("inetOrgPerson");
        entity.setUserIdAttribute("uid");
        entity.setUserNameAttribute("cn");
        entity.setUserEmailAttribute("mail");
        entity.setLdapGroupsAsRoles(true);
        entity.setGroupType("dynamic");
        entity.setGroupBaseDn("ou=groups,dc=example,dc=com");
        entity.setGroupSubtree(true);
        entity.setGroupObjectClass("groupOfNames");
        entity.setGroupIdAttribute("cn");
        entity.setGroupMemberAttribute("member");
        entity.setGroupMemberFormat("uid=${username},${dn}");
        entity.setUserMemberOfAttribute("memberOf");
        entity.setEnabled(true);
        entity.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        entity.setUpdatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return entity;
    }

    /** Answers every LDAP bind with success, whatever DN and password it carries. */
    private static final class AcceptingDirectory implements AutoCloseable {

        private final ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        private final AtomicInteger binds = new AtomicInteger();

        AcceptingDirectory() throws IOException {
            Thread.ofVirtual().start(() -> {
                while (!socket.isClosed()) {
                    try (Socket client = socket.accept()) {
                        serve(client);
                    } catch (IOException e) {
                        // The client hung up, or the test is over.
                    }
                }
            });
        }

        private void serve(Socket client) throws IOException {
            InputStream in = client.getInputStream();
            // LDAPMessage ::= SEQUENCE { messageID INTEGER, protocolOp … }, short lengths only.
            while (in.read() == 0x30) {
                byte[] message = in.readNBytes(in.read());
                byte messageId = message[2];
                if (message[3] != 0x60) { // anything but a BindRequest: the client says goodbye
                    return;
                }
                binds.incrementAndGet();
                client.getOutputStream().write(new byte[] {
                    0x30, 0x0c, 0x02, 0x01, messageId, 0x61, 0x07, 0x0a, 0x01, 0x00, 0x04, 0x00, 0x04, 0x00
                });
            }
        }

        int port() {
            return socket.getLocalPort();
        }

        int binds() {
            return binds.get();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
