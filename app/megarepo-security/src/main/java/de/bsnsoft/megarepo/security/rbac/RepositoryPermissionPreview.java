package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.PrivilegeEvaluator;
import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.database.entity.AnonymousAccessSettingsEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.AnonymousAccessJpaRepository;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository.AccountActivity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;
import de.bsnsoft.megarepo.security.auth.GuestAuthenticationToken;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Who would lose access if repository permissions were enforced now.
 *
 * <p>Compares what accounts have done lately, according to the audit log, with what their
 * roles allow. The audit log knows downloads, HEAD requests, uploads and deletions; looking around
 * in the web UI and changing repositories is not in it.
 */
@Service
public class RepositoryPermissionPreview {

    public static final Duration PERIOD = Duration.ofDays(30);

    /** Both need the permission to read. Some accounts only ever ask whether a file is there. */
    private static final Set<String> READS = Set.of("DOWNLOAD", "HEAD");

    /**
     * Something an account has done and may not be able to do any more.
     *
     * @param permission what its roles lack
     * @param certain {@code false} for an upload that may still be possible: the roles have one
     *     of {@code add} and {@code edit}, and which one it took depends on whether something was
     *     replaced, which the audit log does not say
     */
    public record Loss(
            String userId,
            boolean guest,
            String repository,
            String format,
            RepositoryAction permission,
            long requests,
            Instant lastAt,
            boolean certain) {

        private Loss and(Loss other) {
            return new Loss(userId, guest, repository, format, permission, requests + other.requests,
                    lastAt.isAfter(other.lastAt) ? lastAt : other.lastAt, certain);
        }
    }

    /**
     * @param since the start of the period
     * @param coveredSince the oldest entry of the audit log, if it does not reach back that far
     */
    public record Preview(Instant since, Instant coveredSince, List<Loss> losses) {}

    private final AuditLogJpaRepository auditLogRepository;
    private final UserJpaRepository userRepository;
    private final RepositoryJpaRepository repositoryRepository;
    private final AnonymousAccessJpaRepository anonymousAccessRepository;
    private final AccessData accessData;
    private final PrivilegeEvaluator privileges;

    public RepositoryPermissionPreview(
            AuditLogJpaRepository auditLogRepository,
            UserJpaRepository userRepository,
            RepositoryJpaRepository repositoryRepository,
            AnonymousAccessJpaRepository anonymousAccessRepository,
            AccessData accessData,
            PrivilegeEvaluator privileges) {
        this.auditLogRepository = auditLogRepository;
        this.userRepository = userRepository;
        this.repositoryRepository = repositoryRepository;
        this.anonymousAccessRepository = anonymousAccessRepository;
        this.accessData = accessData;
        this.privileges = privileges;
    }

    public Preview preview() {
        // Another instance may just have changed a role; this has to show it.
        accessData.forget(new AccessChangedEvent());

        Instant since = Instant.now().minus(PERIOD);
        Map<String, RepositoryEntity> repositories = repositoryRepository.findAll().stream()
                .collect(Collectors.toMap(RepositoryEntity::getName, Function.identity()));
        Optional<String> guestAccount = anonymousAccessRepository
                .findById(1)
                .filter(AnonymousAccessSettingsEntity::isEnabled)
                .map(AnonymousAccessSettingsEntity::getUserId);

        // Downloads and HEAD requests are counted separately, and lack the same permission.
        Map<List<Object>, Loss> losses = new HashMap<>();
        for (AccountActivity activity : auditLogRepository.summarizeActivitySince(since)) {
            RepositoryEntity repository = repositories.get(activity.getRepository());
            String userId = activity.getUserId();
            boolean guest = GuestAuthenticationToken.isGuestName(userId);
            if (repository == null || (guest && (guestAccount.isEmpty() || !READS.contains(activity.getAction())))) {
                continue; // Not possible today either.
            }
            Optional<Set<String>> roles = guest
                    ? Optional.of(rolesOfGuest(guestAccount.get()))
                    : accessData.account(userId).map(Account::roles); // Empty if it cannot log in any more.
            roles.flatMap(ids -> loss(activity, repository, ids, guest)).ifPresent(loss ->
                    losses.merge(List.of(loss.userId(), loss.repository(), loss.permission()), loss, Loss::and));
        }
        List<Loss> sorted = losses.values().stream()
                .sorted(Comparator.comparing(Loss::userId)
                        .thenComparing(Loss::repository)
                        .thenComparing(Loss::permission))
                .toList();

        Instant oldest = auditLogRepository.findOldestTimestamp().orElseGet(Instant::now);
        return new Preview(since, oldest.isAfter(since) ? oldest : null, sorted);
    }

    private Optional<Loss> loss(AccountActivity activity, RepositoryEntity repository, Set<String> roles, boolean guest) {
        boolean certain = true;
        RepositoryAction missing = null;
        if (READS.contains(activity.getAction())) {
            missing = may(roles, RepositoryAction.READ, repository) ? null : RepositoryAction.READ;
        } else if ("DELETE".equals(activity.getAction())) {
            missing = may(roles, RepositoryAction.DELETE, repository) ? null : RepositoryAction.DELETE;
        } else {
            boolean add = may(roles, RepositoryAction.ADD, repository);
            boolean edit = may(roles, RepositoryAction.EDIT, repository);
            if (!add || !edit) {
                missing = add ? RepositoryAction.EDIT : RepositoryAction.ADD;
                certain = !add && !edit;
            }
        }
        return missing == null
                ? Optional.empty()
                : Optional.of(new Loss(
                        activity.getUserId(),
                        guest,
                        repository.getName(),
                        repository.getFormat(),
                        missing,
                        activity.getRequests(),
                        activity.getLastAt(),
                        certain));
    }

    private boolean may(Set<String> roles, RepositoryAction action, RepositoryEntity repository) {
        return privileges.hasPermission(
                roles, PrivilegeType.REPOSITORY_VIEW, action, repository.getFormat(), repository.getName());
    }

    /** The guest borrows the roles of an account, whatever the state of that account is. */
    private Set<String> rolesOfGuest(String userId) {
        return userRepository.findById(userId).map(UserEntity::getRoles).orElse(Set.of());
    }
}
