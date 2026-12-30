package de.bsnsoft.megarepo.app.config;

import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.repository.network.NetworkProperties;
import de.bsnsoft.megarepo.repository.proxy.OutboundProxyProperties;
import jakarta.servlet.MultipartConfigElement;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

@Configuration
@EnableConfigurationProperties({OutboundProxyProperties.class, NetworkProperties.class})
public class MegaRepoConfig {

    /**
     * Where the web server keeps the parts of an upload by a form, which is how twine, NuGet and the web
     * UI send packages. In its own directory nobody would ever delete what a killed process leaves.
     */
    @Bean
    MultipartConfigElement multipartConfigElement(MultipartProperties properties, TemporaryFiles temporaryFiles) {
        if (!StringUtils.hasText(properties.getLocation())) {
            properties.setLocation(temporaryFiles.directory().toString());
        }
        return properties.createMultipartConfig();
    }
}
