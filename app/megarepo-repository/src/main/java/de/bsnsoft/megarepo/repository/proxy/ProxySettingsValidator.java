package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.network.AddressNotAllowedException;
import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.security.SecretAttributes;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.UnknownHostException;
import java.util.Map;

/**
 * Checks the settings of a proxy repository when they are saved, so that a mistake shows at once.
 * For the addresses this is a convenience: what counts is the check of every connection, see
 * {@link AddressPolicy}.
 */
@Component
public class ProxySettingsValidator {

    private final RemoteHttpClient remoteHttpClient;
    private final RoutingRules routingRules;

    public ProxySettingsValidator(RemoteHttpClient remoteHttpClient, RoutingRules routingRules) {
        this.remoteHttpClient = remoteHttpClient;
        this.routingRules = routingRules;
    }

    /**
     * @param proxy the {@code proxy} block of the attributes of a repository
     * @throws ValidationException if MegaRepo cannot use the addresses in it, or would not, or if
     *                             there is no such routing rule
     */
    public void validate(Map<String, Object> proxy) {
        routingRules.validateAssignment(proxy.get("routingRule"));
        String url = String.valueOf(proxy.get("remoteUrl")).trim();
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new ValidationException("Invalid URL: " + SecretAttributes.withoutUserInfo(url));
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new ValidationException("Only http and https URLs are allowed, got: " + scheme);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new ValidationException("URL must contain a valid host: " + SecretAttributes.withoutUserInfo(url));
        }
        try {
            remoteHttpClient.upstreamHttpClient().check(uri, httpProxy(proxy.get("httpProxy")));
        } catch (AddressNotAllowedException e) {
            throw new ValidationException(e.getMessage());
        } catch (UnknownHostException e) {
            // The message is "host: what the operating system says about it".
            throw new ValidationException("Cannot resolve host: " + e.getMessage().split(": ")[0]
                    + ". If only your HTTP proxy can, set the proxy first, under System → HTTP");
        }
    }

    private static RemoteHttpClient.HttpProxyConfig httpProxy(Object settings) {
        if (!(settings instanceof Map<?, ?> block)
                || !(block.get("host") instanceof String host) || host.isBlank() || block.get("port") == null) {
            return null;
        }
        try {
            return new RemoteHttpClient.HttpProxyConfig(host.trim(), Integer.parseInt(block.get("port").toString().trim()));
        } catch (NumberFormatException e) {
            throw new ValidationException("The port of 'proxy.httpProxy' is not a number");
        }
    }
}
