package de.bsnsoft.megarepo.storage.config;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class StorageAutoConfiguration {

    @Bean
    public BlobStoreDirectories blobStoreDirectories(@Value("${megarepo.data-directory:./data}") String dataDirectory) {
        return new BlobStoreDirectories(dataDirectory);
    }

    @Bean
    public BlobStoreManager blobStoreManager(
            BlobStoreDirectories blobStoreDirectories,
            OutboundNetwork outboundNetwork,
            TemporaryFiles temporaryFiles) {
        return new BlobStoreManager(blobStoreDirectories, outboundNetwork, temporaryFiles);
    }

    @Bean(destroyMethod = "close")
    public TemporaryFiles temporaryFiles() {
        var files = new TemporaryFiles();
        files.removeAbandoned();
        return files;
    }
}
