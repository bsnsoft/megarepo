package de.bsnsoft.megarepo.database.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Refuses to start on a database that a newer version has already migrated.
 *
 * <p>Flyway lets that pass by default, and an old image would then write to tables whose
 * rules it does not know. {@code spring.flyway.ignore-migration-patterns} is empty in
 * {@code application.yml}, so that Flyway itself refuses as well; this check comes first
 * because Flyway's message recommends a "repair", which would delete the record of the
 * newer migrations. Whoever sets the pattern to {@code *:future} takes the risk and gets
 * the old behavior.
 */
@Component
public class SchemaVersionGuard implements FlywayMigrationStrategy {

    private static final Logger log = LoggerFactory.getLogger(SchemaVersionGuard.class);

    private final String applicationVersion;

    public SchemaVersionGuard(@Value("${megarepo.version:unknown}") String applicationVersion) {
        this.applicationVersion = applicationVersion;
    }

    @Override
    public void migrate(Flyway flyway) {
        MigrationInfo[] migrations = flyway.info().all();
        newest(migrations, SchemaVersionGuard::isUnknown).ifPresent(unknown -> {
            String known = newest(migrations, migration -> !isUnknown(migration))
                    .map(migration -> migration.getVersion().getVersion())
                    .orElse("0");
            if (!ignoresNewerMigrations(flyway)) {
                throw new SchemaNewerThanApplicationException(
                        applicationVersion, known, unknown.getVersion().getVersion(), unknown.getDescription());
            }
            log.warn("The database schema has version {}, but MegaRepo {} knows only up to version {}. Starting "
                            + "anyway, because spring.flyway.ignore-migration-patterns allows it.",
                    unknown.getVersion(), applicationVersion, known);
        });
        flyway.migrate();
    }

    private static Optional<MigrationInfo> newest(MigrationInfo[] migrations, Predicate<MigrationInfo> which) {
        return Arrays.stream(migrations)
                .filter(migration -> migration.getVersion() != null)
                .filter(which)
                .max(Comparator.comparing(MigrationInfo::getVersion));
    }

    private static boolean isUnknown(MigrationInfo migration) {
        return migration.getState() == MigrationState.FUTURE_SUCCESS
                || migration.getState() == MigrationState.FUTURE_FAILED;
    }

    private static boolean ignoresNewerMigrations(Flyway flyway) {
        return Arrays.stream(flyway.getConfiguration().getIgnoreMigrationPatterns())
                .anyMatch(pattern -> pattern.matchesMigration(true, MigrationState.FUTURE_SUCCESS));
    }
}
