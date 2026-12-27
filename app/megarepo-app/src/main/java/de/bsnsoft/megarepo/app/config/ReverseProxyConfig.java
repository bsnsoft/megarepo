package de.bsnsoft.megarepo.app.config;

import de.bsnsoft.megarepo.repository.network.NetworkSettingsService;
import org.apache.catalina.Valve;
import org.apache.catalina.valves.RemoteIpValve;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.tomcat.TomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.util.ArrayList;

/**
 * Puts {@link ForwardedHeadersValve} in charge of the {@code X-Forwarded-*} headers.
 *
 * <p>Also where {@code server.forward-headers-strategy=native} is set, as the documentation
 * recommended before 0.12.0. The valve that comes with it is taken out again: it would believe
 * a client first and leave nothing to decide here.
 */
@Configuration
class ReverseProxyConfig {

    private static final Logger log = LoggerFactory.getLogger(ReverseProxyConfig.class);

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    WebServerFactoryCustomizer<TomcatWebServerFactory> forwardedHeaders(ObjectProvider<NetworkSettingsService> settings) {
        return factory -> {
            var valves = new ArrayList<Valve>(factory.getEngineValves());
            valves.removeIf(valve -> {
                if (valve instanceof RemoteIpValve remoteIp
                        && !new RemoteIpValve().getInternalProxies().equals(remoteIp.getInternalProxies())) {
                    log.warn("server.tomcat.remoteip.internal-proxies has no effect any more. List your reverse "
                            + "proxies in megarepo.network.trusted-proxies.");
                }
                return valve instanceof RemoteIpValve;
            });
            valves.addFirst(new ForwardedHeadersValve(settings::getObject));
            factory.setEngineValves(valves);
        };
    }
}
