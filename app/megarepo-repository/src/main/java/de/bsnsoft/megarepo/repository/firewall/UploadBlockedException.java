package de.bsnsoft.megarepo.repository.firewall;

/**
 * The repository firewall refuses an upload. Thrown before anything is stored, so there is
 * nothing to undo; whoever answers the client turns it into the 403.
 */
public class UploadBlockedException extends RuntimeException {

    private final transient FirewallEvaluation evaluation;
    private final transient FirewallBlockResponse.Context context;

    public UploadBlockedException(FirewallEvaluation evaluation, FirewallBlockResponse.Context context) {
        super(FirewallBlockResponse.summary(evaluation, context));
        this.evaluation = evaluation;
        this.context = context;
    }

    public FirewallEvaluation evaluation() {
        return evaluation;
    }

    /** What {@link FirewallBlockResponse} needs to render the refusal. */
    public FirewallBlockResponse.Context context() {
        return context;
    }
}
