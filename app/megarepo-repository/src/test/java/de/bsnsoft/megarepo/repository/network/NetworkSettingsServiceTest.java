package de.bsnsoft.megarepo.repository.network;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.net.InetAddresses;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.network.AddressNotAllowedException;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import de.bsnsoft.megarepo.database.entity.NetworkSettingsEntity;
import de.bsnsoft.megarepo.database.repository.NetworkSettingsJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NetworkSettingsServiceTest {

    private final NetworkSettingsEntity row = new NetworkSettingsEntity();
    private final OutboundNetwork network = new OutboundNetwork();
    private NetworkSettingsService service;

    @BeforeEach
    void start() {
        start(new NetworkProperties(null, null));
    }

    private void start(NetworkProperties properties) {
        var repository = mock(NetworkSettingsJpaRepository.class);
        when(repository.findById(1)).thenReturn(Optional.of(row));
        when(repository.findForUpdate()).thenReturn(Optional.of(row));
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        service = new NetworkSettingsService(repository, properties, network, mock(PlatformTransactionManager.class),
                "http://osv-mirror.corp.example/", "");
        service.afterSingletonsInstantiated();
    }

    /** What V26 leaves behind in an installation with repositories. */
    private void upgraded(String upstreams) {
        row.setUpstreamsToCheck(upstreams);
        row.setTakeUpstreamsUntil(Instant.now().plus(Duration.ofDays(14)));
        row.setTakeProxiesUntil(Instant.now().plus(Duration.ofDays(14)));
        start();
    }

    private void assertReachable(String address) {
        assertThatCode(() -> network.current().addresses().resolve(address)).doesNotThrowAnyException();
    }

    private void assertRefused(String address) {
        assertThatThrownBy(() -> network.current().addresses().resolve(address))
                .isInstanceOf(AddressNotAllowedException.class);
    }

    private boolean trusts(String peer) {
        return service.isTrustedProxy(InetAddresses.forString(peer), true);
    }

    // ---- Private networks ----

    @Test
    @DisplayName("private networks are open once they are listed, in the UI or for the deployment")
    void privateNetworks() {
        assertRefused("10.1.2.3");

        service.save(List.of("10.1.0.0/16", " "), null, null);
        assertReachable("10.1.2.3");
        assertRefused("10.2.2.3");

        start(new NetworkProperties(List.of("192.168.7.5"), null));
        assertReachable("10.1.2.3");
        assertReachable("192.168.7.5");
        assertRefused("192.168.7.6");
        assertThat(service.current().configuredPrivateNetworks()).containsExactly("192.168.7.5");
    }

    @Test
    @DisplayName("what can never be allowed is not accepted as an entry either")
    void forbiddenEntries() {
        for (String entry : List.of("127.0.0.0/8", "169.254.169.254", "203.0.113.0/24", "nonsense")) {
            assertThatThrownBy(() -> service.save(List.of(entry), null, null)).isInstanceOf(ValidationException.class);
        }
        assertThatThrownBy(() -> service.save(null, List.of("proxy without port"), null))
                .isInstanceOf(ValidationException.class);
        assertThat(service.current().allowedPrivateNetworks()).isEmpty();

        // Everything private is a choice an operator can make. This machine still stays closed.
        service.save(List.of("0.0.0.0/0"), null, null);
        assertReachable("10.1.2.3");
        assertRefused("127.0.0.1");
        assertRefused("169.254.169.254");
    }

    @Test
    @DisplayName("another instance notices a change")
    void refresh() {
        row.setAllowedPrivateNetworks("10.0.0.0/8");
        assertRefused("10.1.2.3");
        service.refresh();
        assertReachable("10.1.2.3");
    }

    @Test
    @DisplayName("an upstream from before the upgrade goes on working, and opens its private network")
    void takesOverUpstreams() {
        upgraded("10.1.2.3,192.168.1.9");

        assertReachable("10.1.2.3");
        assertThat(service.current().allowedPrivateNetworks()).containsExactly("10.0.0.0/8");
        // The storage server next door, which nobody had to know about.
        assertReachable("10.99.0.1");
        // Not everything private, and not on behalf of somebody else.
        assertRefused("172.16.0.1");
        assertRefused("192.168.1.10");
        assertThat(row.getUpstreamsToCheck()).isEqualTo("192.168.1.9");
    }

    @Test
    @DisplayName("upstreams from before the upgrade are looked up without waiting for a request")
    void checksUpstreams() {
        upgraded("10.1.2.3,192.0.2.7,127.0.0.1,does-not-exist.invalid");

        service.checkUpstreams();

        assertThat(service.current().allowedPrivateNetworks()).containsExactly("10.0.0.0/8");
        assertThat(row.getUpstreamsToCheck()).isEqualTo("does-not-exist.invalid");
        assertRefused("127.0.0.1");
    }

    @Test
    @DisplayName("names a forward proxy looks up are none of our networks, but this machine is still named")
    void checksUpstreamsBehindProxy() {
        var log = new ListAppender<ILoggingEvent>();
        log.start();
        ((Logger) LoggerFactory.getLogger(NetworkSettingsService.class)).addAppender(log);
        network.useProxy(new OutboundProxy("proxy.corp.example", 3128, null, null, List.of()));
        upgraded("nexus.corp.example,localhost");

        service.checkUpstreams();

        assertThat(row.getUpstreamsToCheck()).isEmpty();
        assertThat(service.current().allowedPrivateNetworks()).isEmpty();
        assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage)
                .filteredOn(message -> message.startsWith("The upstream "))
                .singleElement().asString().startsWith("The upstream 'localhost' is at localhost.");
    }

    @Test
    @DisplayName("two weeks after the upgrade nothing is added any more")
    void takeoverEnds() {
        row.setUpstreamsToCheck("10.1.2.3");
        row.setTakeUpstreamsUntil(Instant.now().minusSeconds(1));
        row.setTakeProxiesUntil(Instant.now().minusSeconds(1));
        start();

        assertRefused("10.1.2.3");
        assertThat(trusts("10.0.0.9")).isFalse();
    }

    @Test
    @DisplayName("a mirror set for the deployment may be private, without a list")
    void configuredMirror() {
        assertThatCode(() -> network.current().addresses()
                        .resolvingWith(host -> new java.net.InetAddress[] {InetAddresses.forString("10.5.5.5")})
                        .resolve("osv-mirror.corp.example"))
                .doesNotThrowAnyException();
    }

    // ---- Reverse proxies ----

    @Test
    @DisplayName("a stranger is not believed, and the UI shows who it was")
    void strangers() {
        assertThat(trusts("127.0.0.1")).isTrue();
        assertThat(trusts("10.0.0.9")).isFalse();
        assertThat(service.current().ignoredProxies()).containsExactly("10.0.0.9");

        service.save(null, null, List.of("10.0.0.8/31"));
        assertThat(trusts("10.0.0.9")).isTrue();
        assertThat(service.current().ignoredProxies()).isEmpty();
        assertThat(service.current().trustedProxies()).containsExactly("10.0.0.8/31");
        assertThat(trusts("10.0.0.10")).isFalse();
    }

    @Test
    @DisplayName("a reverse proxy from before the upgrade is added when it is seen")
    void takesOverProxies() {
        upgraded("");

        assertThat(service.isTrustedProxy(InetAddresses.forString("10.0.0.9"), false)).isFalse();
        assertThat(trusts("10.0.0.9")).isTrue();
        assertThat(trusts("203.0.113.9")).isFalse();
        assertThat(service.current().trustedProxies()).containsExactly("10.0.0.9");
        // Now also for requests that say less.
        assertThat(service.isTrustedProxy(InetAddresses.forString("10.0.0.9"), false)).isTrue();
    }

    @Test
    @DisplayName("not every client becomes a reverse proxy, and none comes back after it was removed")
    void takeoverIsLimited() {
        upgraded("");
        for (int i = 1; i <= 25; i++) {
            trusts("10.0.0." + i);
        }
        assertThat(service.current().trustedProxies()).hasSize(20);

        service.save(null, null, List.of("10.0.0.1"));
        assertThat(trusts("10.0.0.2")).isFalse();
        assertThat(service.current().trustedProxies()).containsExactly("10.0.0.1");
    }

    @Test
    @DisplayName("proxies set for the deployment replace the default")
    void configuredProxies() {
        start(new NetworkProperties(null, List.of("10.0.0.0/24")));

        assertThat(trusts("10.0.0.9")).isTrue();
        assertThat(service.isListedProxy(InetAddresses.forString("10.0.0.9"))).isTrue();
        assertThat(service.isListedProxy(InetAddresses.forString("10.0.1.9"))).isFalse();
    }
}
