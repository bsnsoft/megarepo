package de.bsnsoft.megarepo.database.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Ends the log of the refused start with what to do, instead of with a stack trace. */
public class SchemaNewerThanApplicationFailureAnalyzer
        extends AbstractFailureAnalyzer<SchemaNewerThanApplicationException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, SchemaNewerThanApplicationException cause) {
        return new FailureAnalysis(
                cause.getMessage(),
                "Start the newer version again. To go back to this one, first restore the backup of the database "
                        + "and of the data directory from before the upgrade, see \"Rollback Procedure\" in "
                        + "https://github.com/bsnsoft/megarepo/blob/main/docs/upgrade-guide.md",
                cause);
    }
}
