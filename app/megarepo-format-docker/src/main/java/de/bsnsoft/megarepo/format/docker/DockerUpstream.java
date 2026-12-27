package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.security.SecretAttributes;

import java.net.URI;
import java.util.Map;
import java.util.Set;

/**
 * The upstream registry of a proxy repository, as its {@code proxy} attributes describe it.
 *
 * @param url       without a slash at the end and without user info
 * @param username  {@code null} if the upstream needs no login
 * @param httpProxy the HTTP proxy of this repository, {@code null} for the one of the instance
 */
record DockerUpstream(String url, String username, String password, HttpProxy httpProxy) {

    static final String DOCKER_HUB = "https://registry-1.docker.io";

    static final Set<String> DOCKER_HUB_HOSTS =
            Set.of("registry-1.docker.io", "index.docker.io", "registry.hub.docker.com");

    record HttpProxy(String host, int port, String username, String password) {}

    static DockerUpstream of(RepositoryConfig repo) {
        Map<?, ?> proxy = map(repo.attributes().get("proxy"));
        String url = string(proxy.get("remoteUrl"));
        url = url == null ? DOCKER_HUB : SecretAttributes.withoutUserInfo(url.trim());
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }

        // The same two forms ProxyFetchService reads.
        Map<?, ?> login = string(proxy.get("username")) != null ? proxy : map(proxy.get("authentication"));
        String username = string(login.get("username"));
        String password = string(login.get("password"));
        boolean complete = username != null && password != null;
        return new DockerUpstream(
                url, complete ? username : null, complete ? password : null, httpProxy(map(proxy.get("httpProxy"))));
    }

    private static HttpProxy httpProxy(Map<?, ?> attributes) {
        String host = string(attributes.get("host"));
        Object port = attributes.get("port");
        if (host == null || port == null) {
            return null;
        }
        return new HttpProxy(
                host,
                port instanceof Number number ? number.intValue() : Integer.parseInt(port.toString()),
                string(attributes.get("username")),
                string(attributes.get("password")));
    }

    URI uri() {
        return URI.create(url);
    }

    boolean hasCredentials() {
        return username != null;
    }

    String basicAuthorization() {
        return DockerProxyClient.basicAuthorization(username, password);
    }

    /**
     * The name an image has at the upstream. The official images of Docker Hub are called
     * {@code library/nginx} there. The Docker client only adds that when it talks to Docker
     * Hub itself, so {@code docker pull megarepo.example.com/nginx} asks for {@code nginx}.
     */
    String imageName(String requested) {
        return !requested.contains("/") && DOCKER_HUB_HOSTS.contains(uri().getHost())
                ? "library/" + requested
                : requested;
    }

    /** Leaves the passwords out, which the generated method would not. */
    @Override
    public String toString() {
        return "DockerUpstream[" + url + "]";
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text : null;
    }
}
