package de.bsnsoft.megarepo.repository;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * Under which path a hosted repository keeps the file that a client asks for.
 *
 * <p>In an address, {@code %2B} and {@code +} are the same character, and a space can only be
 * written as {@code %20}. Which spelling a client uses is up to it: Maven asks for
 * {@code lib-1.0+build.jar} and Gradle for {@code lib-1.0%2Bbuild.jar}. So the file is stored under
 * its name and not under the way somebody has written it, which is also how uploads through the
 * web UI and the REST API are stored.
 *
 * <p>Up to 0.12.0 it was stored as it came. What is there from that time is found under the address
 * it was uploaded to, and stays in place when it is uploaded again.
 */
@Component
public class HostedPaths {

    private final AssetJpaRepository assets;

    public HostedPaths(AssetJpaRepository assets) {
        this.assets = assets;
    }

    /** The path unchanged if the repository is not a hosted one: a proxy asks its upstream with it. */
    public String of(RepositoryConfig repo, String path) {
        if (repo.type() != RepositoryType.HOSTED || path.indexOf('%') < 0) {
            return path;
        }
        return assets.findByRepositoryIdAndPath(repo.id(), path).isPresent()
                ? path
                : UriUtils.decode(path, StandardCharsets.UTF_8);
    }
}
