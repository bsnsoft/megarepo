package de.bsnsoft.megarepo.repository.firewall;

import de.bsnsoft.megarepo.core.firewall.FirewallMode;
import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.function.Supplier;

/**
 * The upload side of the enforcement path, as one call a format handler makes before it stores
 * a component.
 *
 * <h2>Why the format handlers ask</h2>
 *
 * Only they know what is being stored. The path of the request says it for {@code mvn deploy};
 * {@code npm publish}, {@code twine upload} and {@code nuget push} name neither the file nor the
 * version there, and an upload through the REST API has no such path at all. All ways in meet
 * where the handler stores the component, so that is where the question is asked.
 *
 * <h2>Why before anything is stored</h2>
 *
 * An upload may replace an artifact of the same name. Refusing it afterwards means putting back
 * the old file with its checksums, manifest and tags; refused first, it was never gone.
 *
 * <h2>What it costs when switched off</h2>
 *
 * Nothing: with the master switch off, or a repository that is not in {@code QUARANTINE}, it
 * returns having issued at most one indexed read and usually none.
 *
 * <h2>Docker</h2>
 *
 * Does not ask. An image has no package coordinates, no advisory names it, and its downloads are
 * not judged either, so no verdict could come of it.
 *
 * <h2>No timeout</h2>
 *
 * Unlike a download this runs inline on the request thread. A publish has already
 * paid for a body transfer, so the same handful of indexed reads
 * a download performs is not what will make it slow; and wrapping it in the
 * enforcement pool would let a saturated pool refuse a release for a reason that
 * has nothing to do with the artifact — a fail-closed repository would turn pool
 * pressure into failed deployments. If a bound is wanted later it belongs on the
 * pool, not here.
 */
@Service
public class FirewallUploadGate {

    private static final Logger log = LoggerFactory.getLogger(FirewallUploadGate.class);

    private final FirewallEnforcementSettingsService enforcementSettings;
    private final FirewallEvaluationService evaluationService;
    private final FirewallUploadEvaluator uploadEvaluator;
    private final FirewallViolationRecorder recorder;
    private final FirewallBlockProperties blockProperties;

    public FirewallUploadGate(
            FirewallEnforcementSettingsService enforcementSettings,
            FirewallEvaluationService evaluationService,
            FirewallUploadEvaluator uploadEvaluator,
            FirewallViolationRecorder recorder,
            FirewallBlockProperties blockProperties) {
        this.enforcementSettings = enforcementSettings;
        this.evaluationService = evaluationService;
        this.uploadEvaluator = uploadEvaluator;
        this.recorder = recorder;
        this.blockProperties = blockProperties;
    }

    /**
     * Asks whether a component may be stored. Call it before the first change to what the
     * repository holds.
     *
     * @param repository the repository that would store it — through a group, the writable
     *     member, never the group itself
     * @param path the path the file would be stored under
     * @param coordinates what the component is
     * @param sha256 the digest of the file, which identifies a component without package
     *     coordinates. Only asked for when a verdict is needed
     * @throws UploadBlockedException if the policy refuses it
     */
    public void check(
            RepositoryConfig repository,
            String path,
            ComponentCoordinates coordinates,
            Supplier<String> sha256) {
        HttpServletRequest request = RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes ? attributes.getRequest() : null;
        String requested = RepositoryRouter.requestedRepository(request, repository);
        String viaGroup = requested.equals(repository.name()) ? null : requested;

        FirewallEvaluation verdict = evaluate(repository, path, coordinates, sha256, request == null
                ? new FirewallRequestContext("anonymous", null, path, null)
                : new FirewallRequestContext(RepositoryRouter.currentUser(request),
                        RepositoryRouter.clientIp(request), path, request.getMethod(), viaGroup));
        if (verdict.blocked()) {
            throw new UploadBlockedException(verdict, new FirewallBlockResponse.Context(
                    viaGroup,
                    request == null ? null : RepositoryRouter.externalBaseUrl(request),
                    blockProperties,
                    true));
        }
    }

    /**
     * Never throws: a firewall fault publishes the artifact, the same way a
     * firewall fault serves one.
     */
    FirewallEvaluation evaluate(
            RepositoryConfig repository,
            String path,
            ComponentCoordinates coordinates,
            Supplier<String> sha256,
            FirewallRequestContext context) {

        FirewallRepositorySettings settings = FirewallRepositorySettings.fallback(FirewallMode.OFF);
        try {
            if (repository == null || path == null || coordinates == null
                    || repository.type() != RepositoryType.HOSTED
                    || !enforcementSettings.enforcementEnabled()) {
                return notEnforcing(repository, path, settings);
            }

            settings = evaluationService.resolveSettings(repository.id());
            if (!settings.enforces()) {
                return notEnforcing(repository, path, settings);
            }

            // Described the way the handler is about to store it; this one is never saved.
            ComponentEntity component = new ComponentEntity();
            component.setRepositoryId(repository.id());
            component.setFormat(repository.format());
            component.setNamespace(coordinates.namespace());
            component.setName(coordinates.name());
            component.setVersion(coordinates.version());

            FirewallEvaluation verdict = uploadEvaluator.evaluate(
                    repository.id(),
                    repository.name(),
                    repository.type(),
                    path,
                    component,
                    sha256.get(),
                    context);
            record(verdict, context);
            return verdict;

        } catch (RuntimeException e) {
            log.warn("Repository firewall upload evaluation failed for {}/{} — the upload was allowed",
                    repository == null ? "?" : repository.name(), path, e);
            return notEnforcing(repository, path, settings)
                    .withOutcome(FirewallEvaluation.Outcome.FAILED);
        }
    }

    /**
     * Writes what the policy concluded about the publish to
     * {@code firewall_violation}.
     *
     * <p>{@link FirewallUploadEvaluator} decides and holds; it does not record.
     * Doing it here keeps the audit trail for an upload the same shape, the same
     * table and the same de-duplication as the one for a download — an operator
     * asking "what has this policy refused?" should not have to know which
     * direction the artifact was travelling.
     *
     * <p>Inline rather than off a pool thread, unlike the download path. A
     * download is recorded after the bytes are already on the wire, so the write
     * must not delay the client; a publish is still being answered, the client is
     * already paying for a blob write, and a refused upload whose reason never
     * reached the log is the one case where the record matters most.
     *
     * <p>A verdict taken from an existing quarantine entry writes nothing, exactly
     * as on the download side — see
     * {@link FirewallDecision#fromQuarantineQueue()}. The entry is the record, and
     * it counts its own hits.
     *
     * <p>A failure changes nothing: the verdict has been reached, and a log write
     * must not be able to turn a refusal into an acceptance.
     */
    private void record(FirewallEvaluation verdict, FirewallRequestContext context) {
        if (!verdict.enforcementEvaluated() || verdict.decision().fromQuarantineQueue()) {
            return;
        }
        try {
            recorder.recordDecision(verdict, context);
        } catch (RuntimeException e) {
            log.warn("Could not record the firewall decision for the upload {}/{}",
                    verdict.repositoryName(), verdict.path(), e);
        }
    }

    private static FirewallEvaluation notEnforcing(
            RepositoryConfig repository, String path, FirewallRepositorySettings settings) {
        return new FirewallEvaluation(
                repository == null ? null : repository.id(),
                repository == null ? null : repository.name(),
                path,
                settings,
                null,
                List.of(),
                FirewallEvaluation.Outcome.NOT_ENFORCING);
    }
}
