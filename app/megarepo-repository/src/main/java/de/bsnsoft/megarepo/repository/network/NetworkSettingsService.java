package de.bsnsoft.megarepo.repository.network;

import com.google.common.net.InetAddresses;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.network.AddressNotAllowedException;
import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.IpNetwork;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import de.bsnsoft.megarepo.database.entity.NetworkSettingsEntity;
import de.bsnsoft.megarepo.database.repository.NetworkSettingsJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The network settings an administrator can change: private networks MegaRepo may fetch from,
 * forward proxies of single repositories that may be anywhere, and reverse proxies whose
 * {@code X-Forwarded-*} headers count. Changes apply at once here, and within
 * {@link #REFRESH_SECONDS} seconds on other instances.
 *
 * <p><b>After an upgrade.</b> Versions before 0.12.0 contacted private networks without asking,
 * and believed the headers of everybody. What an existing installation relies on goes on
 * working: for two weeks, the private network of an upstream that was there before the upgrade,
 * and a reverse proxy in a private network, are added to the lists when they are seen for the
 * first time. The log and the UI say so, and an administrator can take them out again.
 */
@Service
public class NetworkSettingsService implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(NetworkSettingsService.class);

    private static final int REFRESH_SECONDS = 30;
    private static final Duration RETRY_LOOKUPS = Duration.ofMinutes(10);
    private static final int MAX_TAKEN_OVER_PROXIES = 20;
    private static final int MAX_REMEMBERED_STRANGERS = 100;

    /**
     * @param allowedPrivateNetworks    set in the UI
     * @param approvedHttpProxies       set in the UI, as {@code host:port}
     * @param trustedProxies            set in the UI
     * @param configuredPrivateNetworks set for the deployment
     * @param configuredTrustedProxies  set for the deployment, or the default
     * @param ignoredProxies            addresses that sent {@code X-Forwarded-*} headers to this
     *                                  instance and were not believed
     */
    public record NetworkSettings(
            List<String> allowedPrivateNetworks,
            List<String> approvedHttpProxies,
            List<String> trustedProxies,
            List<String> configuredPrivateNetworks,
            List<String> configuredTrustedProxies,
            List<String> ignoredProxies) {}

    /** The row in the database, read into a form that can be asked. */
    private record Applied(
            Set<IpNetwork> privateNetworks,
            Set<String> approvedProxies,
            Set<IpNetwork> trustedProxies,
            Set<String> upstreamsToCheck,
            Instant takeUpstreamsUntil,
            Instant takeProxiesUntil) {

        boolean takesOverUpstreams() {
            return takeUpstreamsUntil != null && Instant.now().isBefore(takeUpstreamsUntil);
        }

        boolean takesOverProxies() {
            return takeProxiesUntil != null && Instant.now().isBefore(takeProxiesUntil)
                    && trustedProxies.size() < MAX_TAKEN_OVER_PROXIES;
        }
    }

    private final NetworkSettingsJpaRepository repository;
    private final OutboundNetwork network;
    private final TransactionTemplate ownTransaction;
    private final List<IpNetwork> configuredNetworks;
    private final List<IpNetwork> configuredProxies;
    private final boolean proxiesAreConfigured;

    /** Addresses an operator has written into the configuration of the deployment. */
    private final Set<String> configuredHosts;

    private final Set<String> ignoredProxies = ConcurrentHashMap.newKeySet();
    private volatile Applied applied;
    private volatile Instant nextLookup = Instant.MIN;

    public NetworkSettingsService(
            NetworkSettingsJpaRepository repository,
            NetworkProperties properties,
            OutboundNetwork network,
            PlatformTransactionManager transactionManager,
            @Value("${megarepo.firewall.advisory.osv.base-url:}") String osvUrl,
            @Value("${megarepo.firewall.ghsa.base-url:}") String ghsaUrl) {
        this.repository = repository;
        this.network = network;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.configuredNetworks = parse(
                "megarepo.network.allowed-private-networks", properties.allowedPrivateNetworks(),
                AddressPolicy::parsePrivateNetwork);
        this.proxiesAreConfigured = properties.trustedProxies() != null;
        this.configuredProxies = proxiesAreConfigured
                ? parse("megarepo.network.trusted-proxies", properties.trustedProxies(), IpNetwork::parse)
                : ReverseProxies.trustedByDefault();
        this.configuredHosts = Stream.of(osvUrl, ghsaUrl)
                .map(NetworkSettingsService::hostOf).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /** Before the first request arrives. */
    @Override
    public void afterSingletonsInstantiated() {
        apply(read(repository.findById(1).orElseGet(NetworkSettingsEntity::new)));
        log.info("X-Forwarded-* headers count from {}", Stream.concat(configuredProxies.stream(),
                applied.trustedProxies().stream()).map(IpNetwork::toString).collect(Collectors.joining(", ")));
    }

    /** Notices changes made on other instances, and looks up upstreams from before the upgrade. */
    @Scheduled(fixedDelay = REFRESH_SECONDS * 1000L)
    public void refresh() {
        Applied stored = read(repository.findById(1).orElseGet(NetworkSettingsEntity::new));
        if (!stored.equals(applied)) {
            apply(stored);
        }
        if (stored.takesOverUpstreams() && !stored.upstreamsToCheck().isEmpty() && Instant.now().isAfter(nextLookup)) {
            nextLookup = Instant.now().plus(RETRY_LOOKUPS);
            // The DNS may take its time, and other tasks wait for this thread.
            Thread.ofVirtual().name("network-settings-lookup").start(this::checkUpstreams);
        }
    }

    public NetworkSettings current() {
        Applied current = applied;
        return new NetworkSettings(
                texts(current.privateNetworks()),
                current.approvedProxies().stream().sorted().toList(),
                texts(current.trustedProxies()),
                texts(configuredNetworks),
                texts(configuredProxies),
                ignoredProxies.stream().sorted().toList());
    }

    /**
     * Replaces the lists that are not {@code null}.
     *
     * @throws ValidationException if an entry cannot be used
     */
    public NetworkSettings save(
            List<String> allowedPrivateNetworks, List<String> approvedHttpProxies, List<String> trustedProxies) {
        List<IpNetwork> networks = validated(allowedPrivateNetworks, AddressPolicy::parsePrivateNetwork);
        List<String> approved = validated(approvedHttpProxies, NetworkSettingsService::parseHostAndPort);
        List<IpNetwork> proxies = validated(trustedProxies, IpNetwork::parse);
        change(row -> {
            if (networks != null) {
                row.setAllowedPrivateNetworks(join(networks));
            }
            if (approved != null) {
                row.setApprovedHttpProxies(join(approved));
            }
            if (proxies != null) {
                row.setTrustedProxies(join(proxies));
                // Whoever has edited the list knows it. One that was removed must not come back.
                row.setTakeProxiesUntil(null);
            }
        });
        log.info("Network settings changed: allowed private networks {}, approved proxies of repositories {}, "
                + "trusted reverse proxies {}", current().allowedPrivateNetworks(), current().approvedHttpProxies(),
                current().trustedProxies());
        return current();
    }

    /**
     * Whether an address in {@code X-Forwarded-For} is one more proxy, so that the client is the
     * one before it. Only for proxies somebody has listed: the default can include networks
     * clients are in as well, and those must not name another address in their place.
     */
    public boolean isListedProxy(InetAddress address) {
        return address.isLoopbackAddress()
                || proxiesAreConfigured && configuredProxies.stream().anyMatch(proxy -> proxy.contains(address))
                || applied.trustedProxies().stream().anyMatch(proxy -> proxy.contains(address));
    }

    /**
     * Whether the {@code X-Forwarded-*} headers of a request count.
     *
     * @param peer who has made the connection
     * @param asReverseProxy whether it says how clients reach it, which forward proxies do not
     */
    public boolean isTrustedProxy(InetAddress peer, boolean asReverseProxy) {
        Applied current = applied;
        if (Stream.concat(configuredProxies.stream(), current.trustedProxies().stream())
                .anyMatch(proxy -> proxy.contains(peer))) {
            return true;
        }
        if (asReverseProxy && current.takesOverProxies() && AddressPolicy.isPrivate(peer)) {
            takeOver(peer);
            return true;
        }
        String address = InetAddresses.toAddrString(peer);
        if (ignoredProxies.size() < MAX_REMEMBERED_STRANGERS && ignoredProxies.add(address)) {
            log.warn("{} sends X-Forwarded-* headers and is not a trusted reverse proxy. They are ignored: MegaRepo "
                    + "takes it for the client, and links in npm and NuGet documents and the Docker login do not "
                    + "lead through it. If it is your reverse proxy, add it under System → HTTP or to "
                    + "megarepo.network.trusted-proxies.", address);
        }
        return false;
    }

    private synchronized void takeOver(InetAddress proxy) {
        IpNetwork address = IpNetwork.around(proxy, Integer.MAX_VALUE);
        if (applied.trustedProxies().contains(address)) {
            return; // by another request in the meantime
        }
        try {
            change(row -> row.setTrustedProxies(join(with(known(row.getTrustedProxies()), address))));
            log.warn("{} forwards requests to MegaRepo like a reverse proxy. It was added to the trusted reverse "
                    + "proxies, because this installation was upgraded less than two weeks ago. If it is not yours, "
                    + "remove it under System → HTTP.", address);
        } catch (RuntimeException e) {
            log.error("Could not add {} to the trusted reverse proxies: {}", address, e.getMessage());
        }
    }

    // ---- Private networks ----

    /** Asked for private addresses that are on no list. */
    private boolean mayContact(String host, InetAddress address) {
        String name = normalized(host);
        if (configuredHosts.contains(name)) {
            return true;
        }
        if (!applied.takesOverUpstreams() || !applied.upstreamsToCheck().contains(name)) {
            return false;
        }
        takeOver(name, address);
        return true;
    }

    /**
     * The whole range, not only the address: registries send their clients on to a storage server
     * next door, and before the upgrade nobody had to know about that one.
     */
    private synchronized void takeOver(String host, InetAddress address) {
        if (!applied.upstreamsToCheck().contains(host)) {
            return; // by another request in the meantime
        }
        IpNetwork range = AddressPolicy.privateRangeOf(address);
        try {
            change(row -> {
                row.setAllowedPrivateNetworks(join(with(known(row.getAllowedPrivateNetworks()), range)));
                row.setUpstreamsToCheck(without(row.getUpstreamsToCheck(), host));
            });
        } catch (RuntimeException e) {
            log.error("Could not add {} to the allowed private networks: {}", range, e.getMessage());
            return;
        }
        log.warn("The upstream '{}' is in a private network ({}). {} was added to the allowed private networks, "
                        + "because the repository was there before the upgrade. Please replace it by the networks your "
                        + "upstreams are in, under System → HTTP.",
                host, InetAddresses.toAddrString(address), range);
    }

    /** Finds out which of the upstreams from before the upgrade are in a private network. */
    void checkUpstreams() {
        for (String host : applied.upstreamsToCheck()) {
            try {
                OutboundProxy proxy = network.current().proxy().orElse(null);
                boolean literal = InetAddresses.isInetAddress(host);
                if (proxy != null && !proxy.isBypassedFor(host) && !literal) {
                    // The proxy looks it up, and connects. Only the name can be judged.
                    if (!isAllowedName(host)) {
                        reportForbidden(host, host);
                    }
                    settled(host);
                    continue;
                }
                InetAddress[] addresses = InetAddress.getAllByName(host);
                InetAddress inside = Stream.of(addresses).filter(AddressPolicy::isPrivate).findFirst().orElse(null);
                if (inside != null) {
                    takeOver(host, inside);
                } else {
                    if (Stream.of(addresses).allMatch(AddressPolicy::isForbidden)) {
                        reportForbidden(host, InetAddresses.toAddrString(addresses[0]));
                    }
                    settled(host);
                }
            } catch (UnknownHostException e) {
                log.debug("The upstream '{}' cannot be looked up now, trying again later", host);
            } catch (RuntimeException e) {
                log.warn("Could not check the upstream '{}': {}", host, e.getMessage());
            }
        }
    }

    private boolean isAllowedName(String host) {
        try {
            network.current().addresses().requireAllowedName(host);
            return true;
        } catch (AddressNotAllowedException e) {
            return false;
        }
    }

    private static void reportForbidden(String host, String address) {
        log.error("The upstream '{}' is at {}. MegaRepo does not connect to this machine, its local link or cloud "
                + "metadata services any more: its proxy repositories cannot fetch. Use the address of the machine "
                + "in the network instead.", host, address);
    }

    private void settled(String host) {
        change(row -> row.setUpstreamsToCheck(without(row.getUpstreamsToCheck(), host)));
    }

    // ---- The row ----

    private void change(Consumer<NetworkSettingsEntity> change) {
        Applied changed = ownTransaction.execute(status -> {
            NetworkSettingsEntity row = repository.findForUpdate().orElseGet(NetworkSettingsEntity::new);
            change.accept(row);
            return read(repository.save(row));
        });
        apply(changed);
    }

    private synchronized void apply(Applied settings) {
        Applied previous = applied;
        applied = settings;
        if (previous == null
                || !previous.privateNetworks().equals(settings.privateNetworks())
                || !previous.approvedProxies().equals(settings.approvedProxies())) {
            var networks = new LinkedHashSet<>(configuredNetworks);
            networks.addAll(settings.privateNetworks());
            network.useAddresses(
                    AddressPolicy.allowing(networks).askingBeforeRefusal(this::mayContact), settings.approvedProxies());
        }
        ignoredProxies.removeIf(address -> settings.trustedProxies().stream()
                .anyMatch(proxy -> proxy.contains(InetAddresses.forString(address))));
    }

    private static Applied read(NetworkSettingsEntity row) {
        return new Applied(
                known(row.getAllowedPrivateNetworks()),
                new LinkedHashSet<>(split(row.getApprovedHttpProxies())),
                known(row.getTrustedProxies()),
                split(row.getUpstreamsToCheck()).stream()
                        .map(NetworkSettingsService::normalized)
                        .collect(Collectors.toCollection(LinkedHashSet::new)),
                row.getTakeUpstreamsUntil(),
                row.getTakeProxiesUntil());
    }

    /** An entry somebody has broken by hand must not keep MegaRepo from starting. */
    private static Set<IpNetwork> known(String list) {
        var networks = new LinkedHashSet<IpNetwork>();
        for (String entry : split(list)) {
            try {
                networks.add(IpNetwork.parse(entry));
            } catch (IllegalArgumentException e) {
                log.error("Ignoring an entry in network_settings: {}", e.getMessage());
            }
        }
        return networks;
    }

    // ---- Lists ----

    private static <T> List<T> parse(String setting, List<String> entries, Function<String, T> parser) {
        try {
            return entries.stream().map(parser).toList();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(setting + ": " + e.getMessage(), e);
        }
    }

    private static <T> List<T> validated(List<String> entries, Function<String, T> parser) {
        if (entries == null) {
            return null;
        }
        try {
            return entries.stream()
                    .filter(entry -> entry != null && !entry.isBlank())
                    .map(parser)
                    .distinct()
                    .toList();
        } catch (IllegalArgumentException e) {
            throw new ValidationException(e.getMessage());
        }
    }

    private static String parseHostAndPort(String entry) {
        String value = entry.trim().toLowerCase(Locale.ROOT);
        if (!value.matches("[^\\s,/:]+:\\d{1,5}|\\[[0-9a-f:.]+]:\\d{1,5}")) {
            throw new IllegalArgumentException("'" + entry + "' is not a proxy in the form host:port");
        }
        return value;
    }

    private static List<String> split(String list) {
        return list == null
                ? List.of()
                : Stream.of(list.split(",")).map(String::trim).filter(entry -> !entry.isEmpty()).toList();
    }

    private static String join(Collection<?> entries) {
        return entries.stream().map(String::valueOf).distinct().collect(Collectors.joining(","));
    }

    private static List<String> texts(Collection<IpNetwork> networks) {
        return networks.stream().map(IpNetwork::toString).toList();
    }

    private static <T> List<T> with(Collection<T> entries, T added) {
        var result = new ArrayList<>(entries);
        if (!result.contains(added)) {
            result.add(added);
        }
        return result;
    }

    private static String without(String list, String host) {
        return join(split(list).stream().filter(entry -> !normalized(entry).equals(host)).toList());
    }

    private static String normalized(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        return name.startsWith("[") && name.endsWith("]") ? name.substring(1, name.length() - 1) : name;
    }

    private static String hostOf(String url) {
        try {
            String host = url == null || url.isBlank() ? null : URI.create(url.trim()).getHost();
            return host == null ? null : normalized(host);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
