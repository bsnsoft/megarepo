package de.bsnsoft.megarepo.app.config;

import de.bsnsoft.megarepo.repository.network.NetworkProperties;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({OutboundProxyProperties.class, NetworkProperties.class})
public class MegaRepoConfig {
}
