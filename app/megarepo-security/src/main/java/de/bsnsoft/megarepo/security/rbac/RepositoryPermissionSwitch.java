package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.database.entity.RepositoryPermissionSettingsEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryPermissionSettingsJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Whether the privileges of roles are enforced for repositories.
 *
 * <p>On in a new installation. Off in one that existed before the permissions did (V25), until
 * an administrator turns it on: until then every account can read, publish and delete
 * everywhere, as it always could.
 */
@Service
public class RepositoryPermissionSwitch {

    private static final Logger log = LoggerFactory.getLogger(RepositoryPermissionSwitch.class);

    private final RepositoryPermissionSettingsJpaRepository repository;
    private final ApplicationEventPublisher eventPublisher;

    public RepositoryPermissionSwitch(
            RepositoryPermissionSettingsJpaRepository repository, ApplicationEventPublisher eventPublisher) {
        this.repository = repository;
        this.eventPublisher = eventPublisher;
    }

    /** The setting as stored. Requests ask {@link AccessData} instead, which remembers it. */
    public RepositoryPermissionSettingsEntity settings() {
        return repository.findById(RepositoryPermissionSettingsEntity.ID).orElseGet(() -> {
            var missing = new RepositoryPermissionSettingsEntity();
            missing.setEnforced(true);
            return missing;
        });
    }

    @Transactional
    public RepositoryPermissionSettingsEntity turn(boolean enforced, String changedBy) {
        RepositoryPermissionSettingsEntity settings = settings();
        settings.setEnforced(enforced);
        settings.setUpdatedAt(Instant.now());
        settings.setUpdatedBy(changedBy);
        RepositoryPermissionSettingsEntity saved = repository.save(settings);
        eventPublisher.publishEvent(new AccessChangedEvent());
        log.warn("Repository permissions switched {} by {}", enforced ? "ON" : "OFF", changedBy);
        return saved;
    }

    @EventListener(ApplicationReadyEvent.class)
    void explainAtStartup() {
        if (!settings().isEnforced()) {
            log.warn("Repository permissions are not enforced: every account can read, publish and delete in "
                    + "every repository, whatever its roles say. An administrator can see who would lose access "
                    + "and turn them on under Security > Repository Permissions in the web UI. "
                    + "See 'Turning Repository Permissions On' in docs/admin-guide.md");
        }
    }
}
