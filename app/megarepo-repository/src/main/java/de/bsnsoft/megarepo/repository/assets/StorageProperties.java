package de.bsnsoft.megarepo.repository.assets;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings of the blob stores, explained in {@code application.yml}.
 *
 * @param deletionGracePeriod how long a blob is kept after the last asset that used it is gone
 * @param removeOrphanedFiles whether {@link BlobStoreCheck} may delete blobs no asset uses
 */
@ConfigurationProperties(prefix = "megarepo.storage")
public record StorageProperties(
        @DefaultValue("24h") Duration deletionGracePeriod,
        @DefaultValue("false") boolean removeOrphanedFiles) {

    public StorageProperties {
        if (deletionGracePeriod.isNegative()) {
            throw new IllegalArgumentException("megarepo.storage.deletion-grace-period must not be negative");
        }
    }
}
