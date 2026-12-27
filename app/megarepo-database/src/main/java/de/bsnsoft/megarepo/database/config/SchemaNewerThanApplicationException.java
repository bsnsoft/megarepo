package de.bsnsoft.megarepo.database.config;

/** The database was migrated by a version of MegaRepo that is newer than the one starting. */
public class SchemaNewerThanApplicationException extends RuntimeException {

    public SchemaNewerThanApplicationException(
            String applicationVersion, String knownVersion, String schemaVersion, String description) {
        super(("The database was last used by a newer version of MegaRepo. Its schema has version %s (%s), "
                        + "but MegaRepo %s knows only up to version %s. Nothing has been changed.")
                .formatted(schemaVersion, description, applicationVersion, knownVersion));
    }
}
