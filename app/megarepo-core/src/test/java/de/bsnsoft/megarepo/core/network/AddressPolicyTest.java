package de.bsnsoft.megarepo.core.network;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AddressPolicyTest {

    private static AddressPolicy allowing(String... networks) {
        return AddressPolicy.allowing(Stream.of(networks).map(AddressPolicy::parsePrivateNetwork).toList());
    }

    private static AddressPolicy.Resolver answering(String... addresses) {
        return host -> {
            var found = new ArrayList<InetAddress>();
            for (String address : addresses) {
                found.add(InetAddress.getByName(address));
            }
            return found.toArray(InetAddress[]::new);
        };
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "127.0.0.1", "127.8.9.10", "0.0.0.0", "169.254.169.254", "169.254.1.1", "::1", "::", "fe80::1",
        "224.0.0.1", "255.255.255.255", "100.100.100.200", "168.63.129.16", "192.0.0.192", "fd00:ec2::254",
        // The same addresses inside of IPv6: mapped, compatible, NAT64, 6to4
        "::ffff:127.0.0.1", "::ffff:169.254.169.254", "::169.254.169.254", "64:ff9b::a9fe:a9fe", "2002:a9fe:a9fe::1"
    })
    void neverAllowed_whateverIsOnTheList(String address) {
        AddressPolicy everything = allowing("0.0.0.0/0", "fc00::/7").resolvingWith(answering(address));

        assertThatThrownBy(() -> everything.resolve("host.example"))
                .isInstanceOfSatisfying(AddressNotAllowedException.class,
                        refusal -> assertThat(refusal.canBeAllowed()).isFalse());
    }

    @ParameterizedTest
    @CsvSource({
        "10.1.2.3,        10.0.0.0/8",
        "172.16.0.1,      172.16.0.0/12",
        "172.31.255.255,  172.16.0.0/12",
        "192.168.1.5,     192.168.1.5",
        "100.64.3.4,      100.64.0.0/10",
        "fd12:3456::1,    fc00::/7",
        "64:ff9b::a01:203, 10.0.0.0/8",
    })
    void privateNetworks_onlyIfListed(String address, String network) throws Exception {
        assertThatThrownBy(() -> AddressPolicy.publicOnly().resolvingWith(answering(address)).resolve("host.example"))
                .isInstanceOfSatisfying(AddressNotAllowedException.class,
                        refusal -> assertThat(refusal.canBeAllowed()).isTrue());

        assertThat(allowing(network).resolvingWith(answering(address)).resolve("host.example")).hasSize(1);
    }

    @Test
    void privateNetworks_nextToAListedOneStayClosed() {
        assertThatThrownBy(() -> allowing("10.1.0.0/16").resolvingWith(answering("10.2.0.1")).resolve("host.example"))
                .isInstanceOf(AddressNotAllowedException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"151.101.1.1", "2a04:4e42::1", "172.32.0.1", "172.15.255.255", "100.128.0.1", "11.0.0.1"})
    void publicAddressesAreAllowed(String address) throws Exception {
        assertThat(AddressPolicy.publicOnly().resolvingWith(answering(address)).resolve("host.example")).hasSize(1);
    }

    @Test
    void resolve_returnsOnlyWhatIsAllowed() throws Exception {
        AddressPolicy policy = allowing("10.0.0.0/8")
                .resolvingWith(answering("127.0.0.1", "192.168.0.1", "10.0.0.1", "151.101.1.1"));

        assertThat(policy.resolve("host.example"))
                .containsExactly(InetAddress.getByName("10.0.0.1"), InetAddress.getByName("151.101.1.1"));
    }

    @Test
    void resolve_unknownHostIsNotARefusal() {
        AddressPolicy policy = AddressPolicy.publicOnly().resolvingWith(host -> {
            throw new UnknownHostException(host);
        });
        assertThatThrownBy(() -> policy.resolve("host.example")).isInstanceOf(UnknownHostException.class);
    }

    @Test
    void exceptionsAreAskedForPrivateAddressesOnly() throws Exception {
        var asked = new ArrayList<String>();
        AddressPolicy policy = AddressPolicy.publicOnly().askingBeforeRefusal((host, address) -> {
            asked.add(host + "=" + address.getHostAddress());
            return true;
        });

        assertThat(policy.resolvingWith(answering("10.0.0.1")).resolve("nexus.corp")).hasSize(1);
        assertThatThrownBy(() -> policy.resolvingWith(answering("127.0.0.1")).resolve("localhost"))
                .isInstanceOf(AddressNotAllowedException.class);
        assertThat(asked).containsExactly("nexus.corp=10.0.0.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "localhost", "LOCALHOST", "localhost.", "app.localhost", "127.0.0.1", "[::1]", "::1", "[::ffff:127.0.0.1]",
        "2130706433", "0x7f000001", "0x7f.1", "127.1", "0177.0.0.1", "169.254.169.254", "169.254.169.254.",
        "metadata.google.internal", "Metadata.Google.Internal.", "10.0.0.1", "[fe80::1%25eth0]", "[fe80::1%eth0]"
    })
    void behindAProxy_namesOfForbiddenPlacesAreRefused(String host) {
        assertThatThrownBy(() -> AddressPolicy.publicOnly().requireAllowedName(host))
                .isInstanceOf(AddressNotAllowedException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "repo1.maven.org", "nexus.corp", "nexus", "1e100.net", "0x.example", "151.101.1.1", "[2a04:4e42::1]",
        "my-localhost", "10.0.0.1.example"
    })
    void behindAProxy_otherNamesAreUpToTheProxy(String host) {
        assertThatCode(() -> AddressPolicy.publicOnly().requireAllowedName(host)).doesNotThrowAnyException();
    }

    @Test
    void behindAProxy_privateAddressesNeedTheListAsWell() {
        assertThatCode(() -> allowing("10.0.0.0/8").requireAllowedName("10.0.0.1")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.0/8", "169.254.169.254", "::1", "fe80::/10"})
    void list_refusesWhatIsNeverAllowed(String entry) {
        assertThatThrownBy(() -> AddressPolicy.parsePrivateNetwork(entry))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never connects");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nexus.corp", "10.0.0.0/33", "10.0.0/8", "", "10.0.0.0/", "8.8.8.8"})
    void list_refusesWhatIsNoPrivateNetwork(String entry) {
        assertThatThrownBy(() -> AddressPolicy.parsePrivateNetwork(entry)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "10.1.2.3/8, 10.0.0.0/8", "192.168.1.5, 192.168.1.5", "192.168.1.5/32, 192.168.1.5",
        "FD00::1/7, fc00::/7", "172.20.1.1/12, 172.16.0.0/12", "0.0.0.0/0, 0.0.0.0/0"
    })
    void networksAreWrittenInOneForm(String entry, String expected) {
        assertThat(AddressPolicy.parsePrivateNetwork(entry)).hasToString(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "10.1.2.3, 10.0.0.0/8", "172.20.0.5, 172.16.0.0/12", "192.168.7.7, 192.168.0.0/16",
        "100.70.0.1, 100.64.0.0/10", "fd12::1, fc00::/7"
    })
    void privateRangeOf(String address, String expected) throws Exception {
        assertThat(AddressPolicy.privateRangeOf(InetAddress.getByName(address))).hasToString(expected);
    }

    @Test
    void unrestricted_allowsEverything() throws Exception {
        AddressPolicy policy = AddressPolicy.unrestricted();
        assertThat(policy.resolve("127.0.0.1")).hasSize(1);
        assertThatCode(() -> policy.requireAllowedName("localhost")).doesNotThrowAnyException();
    }

    @Test
    void listOfNetworks_isCopied() {
        var networks = new ArrayList<>(List.of(IpNetwork.parse("10.0.0.0/8")));
        AddressPolicy policy = AddressPolicy.allowing(networks);
        networks.clear();
        assertThatCode(() -> policy.requireAllowedName("10.0.0.1")).doesNotThrowAnyException();
    }
}
