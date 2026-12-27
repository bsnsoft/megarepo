package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

/**
 * How a proxy repository reaches its upstream: with which login, and through which HTTP
 * proxy if it has one of its own.
 *
 * <p>The login was entered for the server in the remote URL and is sent to that one only.
 * Metadata may link to files on other servers, as the index of pypi.org does.
 *
 * @param remoteUrl the configured remote URL, {@code null} if there is none
 * @param username  {@code null} if the upstream needs no login
 * @param httpProxy {@code null} for the global outbound proxy settings
 */
public record UpstreamAccess(
        String repository, String remoteUrl, String username, String password, RemoteHttpClient.HttpProxyConfig httpProxy) {

    private static final Logger log = LoggerFactory.getLogger(UpstreamAccess.class);

    /**
     * Reads the {@code proxy} attributes. The login is stored in {@code username} and
     * {@code password}, in older repositories in {@code authentication.username} and
     * {@code authentication.password}.
     */
    public static UpstreamAccess of(RepositoryConfig repo) {
        Map<?, ?> proxy = block(repo.attributes(), "proxy");
        Map<?, ?> login = proxy;
        if (!(proxy.get("username") instanceof String name) || name.isBlank()
                || !(proxy.get("password") instanceof String)) {
            login = block(proxy, "authentication");
        }
        boolean complete = login.get("username") instanceof String && login.get("password") instanceof String;
        return new UpstreamAccess(
                repo.name(),
                proxy.get("remoteUrl") instanceof String url ? url : null,
                complete ? (String) login.get("username") : null,
                complete ? (String) login.get("password") : null,
                httpProxy(block(proxy, "httpProxy")));
    }

    private static Map<?, ?> block(Map<?, ?> attributes, String name) {
        return attributes.get(name) instanceof Map<?, ?> block ? block : Map.of();
    }

    private static RemoteHttpClient.HttpProxyConfig httpProxy(Map<?, ?> settings) {
        if (!(settings.get("host") instanceof String host) || settings.get("port") == null) {
            return null;
        }
        int port = settings.get("port") instanceof Number number
                ? number.intValue()
                : Integer.parseInt(settings.get("port").toString());
        return settings.get("username") instanceof String username && settings.get("password") instanceof String password
                ? new RemoteHttpClient.HttpProxyConfig(host, port, username, password)
                : new RemoteHttpClient.HttpProxyConfig(host, port);
    }

    /** Fetches a URL of the upstream, or one that its metadata links to. */
    public RemoteHttpClient.RemoteResponse fetch(RemoteHttpClient client, String url, Map<String, String> headers)
            throws IOException {
        boolean login = username != null && isUpstream(url);
        RemoteHttpClient.RemoteResponse response = send(client, url, headers, login);
        if (username != null && !login && response != null
                && (response.statusCode() == 401 || response.statusCode() == 403)) {
            log.warn("{} refuses access. The login of proxy repository '{}' was not sent there, because it is for the "
                            + "server in its remote URL. If this is the same server, use this address in the remote URL.",
                    serverOf(url), repository);
        }
        return response;
    }

    private RemoteHttpClient.RemoteResponse send(
            RemoteHttpClient client, String url, Map<String, String> headers, boolean login) throws IOException {
        if (login && httpProxy != null) {
            return client.fetchWithAuthViaProxy(url, username, password, httpProxy, headers);
        } else if (login) {
            return client.fetchWithAuth(url, username, password, headers);
        } else if (httpProxy != null) {
            return client.fetchViaProxy(url, headers, httpProxy);
        }
        return client.fetch(url, headers);
    }

    private boolean isUpstream(String url) {
        try {
            return remoteUrl != null && UpstreamHttpClient.isSameServer(URI.create(remoteUrl), URI.create(url));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String serverOf(String url) {
        URI uri = URI.create(url);
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    /** Without the passwords, which must not end up in a log. */
    @Override
    public String toString() {
        return "UpstreamAccess[%s]".formatted(repository);
    }
}
