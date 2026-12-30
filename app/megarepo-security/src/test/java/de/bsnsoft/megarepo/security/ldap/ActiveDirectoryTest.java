package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.database.entity.LdapServerEntity;
import de.bsnsoft.megarepo.database.repository.LdapServerJpaRepository;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Names;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Standing;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService.Verification;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.naming.directory.Attributes;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.LdapName;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Logins against a domain controller of Active Directory, with the settings from the admin guide. It is made of
 * Samba, so it says nothing about what Windows does differently: that ignores accents in names, and returns no
 * more than 1500 values of an attribute at once.
 */
@Testcontainers
class ActiveDirectoryTest {

    private static final String PASSWORD = "Directory-Test-1";
    private static final String ROOT = "DC=corp,DC=example,DC=com";
    private static final String STAFF = "OU=Staff," + ROOT;
    private static final String GROUPS = "OU=Groups," + ROOT;
    private static final String MANY = "OU=Many," + ROOT;

    /** As it is written in a DN. What a DN, a filter and JNDI treat in a special way, and what is common. */
    private static final List<String> NAMES = List.of(
            "Doe\\, Jane", "Ops/Dev", "The \\\"Boss\\\"", "back\\\\slash", "A\\+B", "a\\;b", "x\\=y", "\\#1",
            "Max (extern) *", "Müller\\, Jörg");

    @Container
    private static final GenericContainer<?> CONTROLLER =
            new GenericContainer<>(new ImageFromDockerfile("megarepo-test-samba", false)
                    .withFileFromClasspath("Dockerfile", "samba/Dockerfile")
                    .withFileFromClasspath("start.sh", "samba/start.sh"))
                    .withEnv("ADMIN_PASSWORD", PASSWORD)
                    .withCreateContainerCmdModifier(create -> create.withHostName("dc1"))
                    .withExposedPorts(636)
                    .waitingFor(Wait.forSuccessfulCommand("ldbsearch -H /var/lib/samba/private/sam.ldb -b '' -s base "
                                    + "&& bash -c '</dev/tcp/localhost/636'")
                            .withStartupTimeout(Duration.ofMinutes(5)));

    private static X509Certificate authority;

    private final LdapServerJpaRepository servers = mock(LdapServerJpaRepository.class);
    private final OutboundNetwork network = new OutboundNetwork();
    private final LdapAuthenticationService directory = new LdapAuthenticationService(servers, network);
    private final LdapServerEntity settings = new LdapServerEntity();

    @BeforeAll
    static void fill() throws Exception {
        authority = CONTROLLER.copyFileFromContainer("/tls/ca.crt", in ->
                (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in));

        run("ldbadd", unit(STAFF) + unit(GROUPS) + unit(MANY)
                + Stream.of("svc-megarepo", "jdoe", "nested", "jörg", "disabled", "expired", "locked", "leaver")
                        .map(name -> user(name, name)).collect(joining())
                + IntStream.range(0, NAMES.size()).mapToObj(i -> user(NAMES.get(i), "special" + i)).collect(joining())
                + IntStream.range(0, 1600).mapToObj(i -> "dn: CN=%d,%s\nobjectClass: contact\n\n".formatted(i, MANY))
                        .collect(joining()));
        List<String> publishers = new ArrayList<>(List.of("jdoe", "jörg", "disabled", "expired", "locked", "leaver"));
        publishers.addAll(NAMES);
        run("ldbadd", group("nx-publisher", publishers.stream().map(name -> "CN=" + name + "," + STAFF))
                + group("Dev\\, Ops", Stream.of("CN=jdoe," + STAFF))
                + group("inner", Stream.of("CN=nested," + STAFF))
                + group("middle", Stream.of("CN=inner," + GROUPS))
                + group("nx-admin", Stream.of("CN=middle," + GROUPS))
                + group("large", Stream.concat(
                        IntStream.range(0, 1600).mapToObj(i -> "CN=" + i + "," + MANY), Stream.of("CN=jdoe," + STAFF))));
    }

    private static String unit(String dn) {
        return "dn: " + dn + "\nobjectClass: organizationalUnit\n\n";
    }

    private static String user(String name, String login) {
        String password = Base64.getEncoder()
                .encodeToString(('"' + PASSWORD + '"').getBytes(StandardCharsets.UTF_16LE));
        return """
                dn: CN=%s,%s
                objectClass: user
                sAMAccountName: %s
                userPrincipalName: %s@corp.example.com
                displayName: Jane Doe
                userAccountControl: 512
                unicodePwd:: %s

                """.formatted(name, STAFF, login, login, password);
    }

    private static String group(String name, Stream<String> members) {
        return "dn: CN=%s,%s\nobjectClass: group\nsAMAccountName: %s\n".formatted(name, GROUPS, name.replaceAll("\\W", ""))
                + members.map(member -> "member: " + member + "\n").collect(joining()) + "\n";
    }

    private static void run(String command, String ldif) throws Exception {
        CONTROLLER.copyFileToContainer(Transferable.of(ldif), "/tmp/changes.ldif");
        ExecResult result = CONTROLLER.execInContainer(
                command, "-H", "/var/lib/samba/private/sam.ldb", "/tmp/changes.ldif");
        assertThat(result.getExitCode()).as(result.getStdout() + result.getStderr()).isZero();
    }

    private static void replace(String user, String attribute, long value) throws Exception {
        run("ldbmodify", "dn: CN=%s,%s\nchangetype: modify\nreplace: %s\n%s: %d\n\n"
                .formatted(user, STAFF, attribute, attribute, value));
    }

    /** As in the admin guide. */
    @BeforeEach
    void settings() {
        network.trust(List.of(authority));
        settings.setId(UUID.randomUUID());
        settings.setName("Corporate directory");
        settings.setEnabled(true);
        settings.setProtocol("ldaps");
        settings.setHostname("localhost");
        settings.setPort(CONTROLLER.getMappedPort(636));
        settings.setSearchBase(ROOT);
        settings.setAuthScheme("simple");
        settings.setAuthUsername("svc-megarepo@corp.example.com");
        settings.setAuthPassword(PASSWORD);
        settings.setConnectionTimeout(30);
        settings.setUserBaseDn("");
        settings.setUserSubtree(true);
        settings.setUserObjectClass("user");
        settings.setUserIdAttribute("sAMAccountName");
        settings.setUserNameAttribute("displayName");
        settings.setUserEmailAttribute("mail");
        settings.setLdapGroupsAsRoles(true);
        settings.setGroupType("dynamic");
        settings.setGroupBaseDn("");
        settings.setGroupSubtree(true);
        settings.setGroupObjectClass("group");
        settings.setGroupIdAttribute("cn");
        settings.setGroupMemberAttribute("member");
        settings.setGroupMemberFormat("${dn}");
        settings.setUserMemberOfAttribute("memberOf");
        when(servers.findAllByEnabledTrueOrderBySortOrder()).thenReturn(List.of(settings));
    }

    /** Groups found from their side, those inside other groups included. */
    private void searchGroupsWithNestedOnes() {
        settings.setGroupType("static");
        settings.setGroupMemberAttribute("member:1.2.840.113556.1.4.1941:");
        settings.setUserMemberOfAttribute(null);
    }

    private Optional<Set<String>> groupsAfterLogin(String user) {
        return directory.authenticate(user, PASSWORD).map(LdapUserInfo::groups);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdoe", "JDoe", "jdoe "})
    @DisplayName("a name leads to the account in any spelling, from the root of the domain")
    void login(String typed) {
        LdapUserInfo entry = directory.authenticate(typed, PASSWORD).orElseThrow();

        assertThat(entry.names()).containsExactly("jdoe");
        assertThat(entry.displayName()).isEqualTo("Jane Doe");
        assertThat(entry.groups()).containsExactlyInAnyOrder("nx-publisher", "Dev, Ops", "large");
    }

    /** Samba, unlike Windows, takes "jorg" for somebody else. */
    @Test
    void nameWithUmlaut() {
        assertThat(directory.authenticate("JÖRG", PASSWORD).orElseThrow().names()).containsExactly("jörg");
    }

    @Test
    @DisplayName("neither a wrong password nor the other two ways to write a name")
    void refused() {
        assertThat(directory.authenticate("jdoe", "wrong")).isEmpty();
        assertThat(directory.authenticate("jdoe@corp.example.com", PASSWORD)).isEmpty();
        assertThat(directory.authenticate("CORP\\jdoe", PASSWORD)).isEmpty();
    }

    @Test
    @DisplayName("userPrincipalName can be the name instead")
    void userPrincipalName() {
        settings.setUserIdAttribute("userPrincipalName");

        assertThat(directory.authenticate("JDoe@corp.example.com", PASSWORD).orElseThrow().names())
                .containsExactly("jdoe@corp.example.com");
        assertThat(directory.authenticate("jdoe", PASSWORD)).isEmpty();
    }

    @Test
    @DisplayName("people can be called anything")
    void namesOfPeople() {
        for (int i = 0; i < NAMES.size(); i++) {
            assertThat(groupsAfterLogin("special" + i)).as(NAMES.get(i)).contains(Set.of("nx-publisher"));
        }
        searchGroupsWithNestedOnes();
        for (int i = 0; i < NAMES.size(); i++) {
            assertThat(groupsAfterLogin("special" + i)).as(NAMES.get(i)).contains(Set.of("nx-publisher"));
        }
    }

    @Test
    @DisplayName("groups inside groups count only when they are searched for from the side of the groups")
    void nestedGroups() {
        assertThat(groupsAfterLogin("nested")).contains(Set.of("inner"));

        searchGroupsWithNestedOnes();
        assertThat(groupsAfterLogin("nested")).contains(Set.of("inner", "middle", "nx-admin"));
        assertThat(groupsAfterLogin("jdoe")).as("one with 1601 members").contains(Set.of("nx-publisher", "Dev, Ops", "large"));
        assertThat(groupsAfterLogin("svc-megarepo")).as("in none").contains(Set.of());
    }

    @Test
    @DisplayName("a session ends when the account is disabled, expired or gone, and it gets no roles from groups")
    void sessions() throws Exception {
        for (String user : List.of("disabled", "expired", "locked", "leaver")) {
            assertThat(directory.lookUp(user, null).groups()).containsExactly("nx-publisher");
        }

        replace("disabled", "userAccountControl", 0x202);
        replace("expired", "accountExpires", fileTime(Instant.now().minusSeconds(60)));
        replace("locked", "accountExpires", fileTime(Instant.now().plusSeconds(3600)));
        replace("locked", "lockoutTime", fileTime(Instant.now()));
        CONTROLLER.execInContainer("samba-tool", "user", "delete", "leaver");

        for (String user : List.of("disabled", "expired", "leaver")) {
            assertThat(directory.authenticate(user, PASSWORD)).as(user).isEmpty();
            assertThat(directory.lookUp(user, null)).as(user)
                    .isEqualTo(new Standing(null, Set.of(), settings.getId(), !user.equals("leaver")));
        }
        assertThat(directory.lookUp("locked", null).groups()).as("wrong passwords, which anybody can send")
                .containsExactly("nx-publisher");
        assertThat(directory.lookUp("jdoe", null).disabled()).isFalse();
    }

    private static long fileTime(Instant time) {
        return (time.toEpochMilli() + 11_644_473_600_000L) * 10_000;
    }

    @Test
    @DisplayName("spellings of a name are told apart from other names")
    void names() throws Exception {
        LdapUserInfo jane = directory.authenticate("jdoe", PASSWORD).orElseThrow();

        assertThat(directory.namesOf(jane, List.of("JDOE", " jdoe", "jörg", "nobody")))
                .isEqualTo(new Names(Set.of("JDOE", " jdoe"), Set.of()));
    }

    /** Windows sends a long list like that by itself, Samba when it is asked to. */
    @Test
    @DisplayName("a list in ranges is read to the end")
    void ranges() throws Exception {
        String dn = "CN=large," + GROUPS;
        LdapContext context = directory.createContext(settings);
        try {
            Attributes first = context.getAttributes(new LdapName(dn), new String[] {"member;range=0-999"});
            assertThat(first.get("member;range=0-999").size()).isEqualTo(1000);

            assertThat(LdapAuthenticationService.allValues(context, dn, first, "member"))
                    .hasSize(1601).doesNotHaveDuplicates().contains("CN=jdoe," + STAFF);
        } finally {
            context.close();
        }
    }

    @Test
    @DisplayName("the check of the settings says what is wrong")
    void verification() {
        assertThat(directory.verify(settings)).isEqualTo(new Verification(true, null));

        settings.setUserBaseDn("ou=users");
        assertThat(directory.verify(settings).message()).startsWith("Cannot search for users in 'ou=users': ");
        settings.setUserBaseDn("");
        settings.setUserObjectClass("inetOrgPerson");
        assertThat(directory.verify(settings).message()).startsWith("The login works, but there is no user in '" + ROOT);
        settings.setUserObjectClass("user");
        settings.setGroupType("static");
        settings.setGroupObjectClass("groupOfNames");
        assertThat(directory.verify(settings)).matches(Verification::success)
                .extracting(Verification::message).asString().startsWith("It shows no groups");
        settings.setAuthPassword("wrong");
        assertThat(directory.verify(settings).message()).startsWith("Cannot connect or log in: ").contains("error code 49");
        network.trust(List.of());
        assertThat(directory.verify(settings).message()).startsWith("Cannot connect or log in: ")
                .contains("certification path");
    }

    @Test
    @DisplayName("a certificate for another host name is refused")
    void certificateOfAnotherHost() {
        settings.setHostname("127.0.0.1");

        assertThat(directory.authenticate("jdoe", PASSWORD)).isEmpty();
        assertThat(directory.verify(settings).message()).as("not that the authority is unknown")
                .contains("No subject alternative names matching IP address 127.0.0.1");
    }
}
