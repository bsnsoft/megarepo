package de.bsnsoft.megarepo.repository.network;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * The network settings of the deployment. They add to what is set in the UI under
 * <em>System → HTTP</em>.
 *
 * @param allowedPrivateNetworks private networks MegaRepo may fetch from, as {@code 10.1.0.0/16}
 *                               or a single address
 * @param trustedProxies         reverse proxies whose {@code X-Forwarded-*} headers count, in the
 *                               same form. {@code null} for the default, see {@link ReverseProxies}
 */
@ConfigurationProperties(prefix = "megarepo.network")
public record NetworkProperties(@DefaultValue List<String> allowedPrivateNetworks, List<String> trustedProxies) {

    public NetworkProperties {
        allowedPrivateNetworks = withoutBlanks(allowedPrivateNetworks);
        trustedProxies = trustedProxies == null || withoutBlanks(trustedProxies).isEmpty()
                ? null
                : withoutBlanks(trustedProxies);
    }

    private static List<String> withoutBlanks(List<String> entries) {
        return entries == null
                ? List.of()
                : entries.stream().map(String::trim).filter(entry -> !entry.isEmpty()).toList();
    }
}
