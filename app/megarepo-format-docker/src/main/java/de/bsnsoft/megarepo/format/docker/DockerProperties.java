package de.bsnsoft.megarepo.format.docker;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/** Settings of the Docker format, explained in {@code application.yml}. */
@ConfigurationProperties(prefix = "megarepo.docker")
public record DockerProperties(@DefaultValue Gc gc, @DefaultValue Proxy proxy) {

    /** @param gracePeriod how long layers without a manifest and idle uploads are kept */
    public record Gc(@DefaultValue("24h") Duration gracePeriod) {}

    /**
     * @param tokenServers token servers that may receive the credentials of a registry on
     *     another host, as {@code registry-host=token-server-host}
     */
    public record Proxy(@DefaultValue List<String> tokenServers) {}
}
