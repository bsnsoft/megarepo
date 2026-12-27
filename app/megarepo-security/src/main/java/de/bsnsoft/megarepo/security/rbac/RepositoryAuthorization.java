package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.PrivilegeEvaluator;
import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import de.bsnsoft.megarepo.core.security.UploadPermission;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.security.auth.GuestAuthenticationToken;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The rules of {@code SecurityConfig} that depend on a repository.
 *
 * <p>Each one consists of two: what applies while permissions are not enforced, which is what
 * applied before there were any and is passed in by {@code SecurityConfig}, and what applies
 * once they are ({@link AccessData#permissionsEnforced()}). Both are in the chain, and nothing
 * behind it decides about access again, with two exceptions the chain cannot know:
 *
 * <ul>
 *   <li>Whether an upload replaces something. The permission {@code edit} is evaluated here and
 *       passed on, see {@link UploadPermission}.
 *   <li>What is in a list or in a body, see {@link RepositoryAccess}.
 * </ul>
 *
 * <p>The meaning of the permissions is that of Nexus, so that roles keep theirs:
 *
 * <ul>
 *   <li>GET and HEAD need {@code read}, POST and PATCH {@code add}, DELETE {@code delete}. A PUT
 *       needs {@code edit} in Nexus; here {@code add} is enough as long as nothing is replaced.
 *   <li>For a group, the permission on the group decides. Its members are not asked, neither
 *       for reading nor for an upload that the group passes on.
 *   <li>Somebody without permission gets a 403, or a 401 with a challenge if they have not said
 *       who they are. For a repository that does not exist the answer is the same, unless they
 *       may use repositories of any name; Nexus answers 404 there and gives away which exist.
 * </ul>
 */
@Component
public class RepositoryAuthorization {

    /** The path variable that names the repository in the patterns of {@code SecurityConfig}. */
    public static final String REPOSITORY = "repository";

    /** The path variable of a single component or asset. */
    public static final String ID = "id";

    private static final String ROLE_PREFIX = "ROLE_";

    private final AccessData accessData;
    private final PrivilegeEvaluator privileges;
    private final RepositoryAccess repositoryAccess;
    private final ComponentJpaRepository componentRepository;
    private final AssetJpaRepository assetRepository;
    private final RepositoryJpaRepository repositoryRepository;
    private final String dockerRepository;

    public RepositoryAuthorization(
            AccessData accessData,
            PrivilegeEvaluator privileges,
            RepositoryAccess repositoryAccess,
            ComponentJpaRepository componentRepository,
            AssetJpaRepository assetRepository,
            RepositoryJpaRepository repositoryRepository,
            @Value("${megarepo.docker.default-repository:docker-hosted}") String dockerRepository) {
        this.accessData = accessData;
        this.privileges = privileges;
        this.repositoryAccess = repositoryAccess;
        this.componentRepository = componentRepository;
        this.assetRepository = assetRepository;
        this.repositoryRepository = repositoryRepository;
        this.dockerRepository = dockerRepository;
    }

    // ── Rules for SecurityConfig ────────────────────────────────────────

    /** Artifacts, in the repository the address names. The method says what happens to them. */
    public AuthorizationManager<RequestAuthorizationContext> content(
            AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return rule(notEnforced, (caller, context) -> content(caller, context, context.getVariables().get(REPOSITORY)));
    }

    /** The same for {@code /v2/**}, which stands for one configured repository. */
    public AuthorizationManager<RequestAuthorizationContext> dockerContent(
            AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return rule(notEnforced, (caller, context) -> content(caller, context, dockerRepository));
    }

    /** What is in the repository named by the parameter {@code repository}. */
    public AuthorizationManager<RequestAuthorizationContext> listing(
            AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return rule(notEnforced, (caller, context) -> repositoryParameter(context.getRequest())
                .map(name -> see(caller, name))
                .orElse(RepositoryAccessDecision.GRANTED)); // the controller asks for the parameter
    }

    /** An upload through the management API, to the repository named by the parameter. */
    public AuthorizationManager<RequestAuthorizationContext> upload(
            AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return rule(notEnforced, (caller, context) -> repositoryParameter(context.getRequest())
                .map(name -> publish(caller, context.getRequest(), name, true))
                .orElse(RepositoryAccessDecision.GRANTED));
    }

    public AuthorizationManager<RequestAuthorizationContext> component(
            RepositoryAction action, AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return stored(action, notEnforced,
                id -> componentRepository.findById(id).map(ComponentEntity::getRepositoryId));
    }

    public AuthorizationManager<RequestAuthorizationContext> asset(
            RepositoryAction action, AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return stored(action, notEnforced, id -> assetRepository.findById(id).map(AssetEntity::getRepositoryId));
    }

    /** The settings of the repository the address names. Whoever uses it may look at them. */
    public AuthorizationManager<RequestAuthorizationContext> settings(
            RepositoryAction action, AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return rule(notEnforced, (caller, context) -> {
            String name = context.getVariables().get(REPOSITORY);
            if (action == RepositoryAction.READ && see(caller, name).isGranted()) {
                return RepositoryAccessDecision.GRANTED;
            }
            return caller.isAccount() && caller.has(PrivilegeType.REPOSITORY_ADMIN, action, name)
                    ? RepositoryAccessDecision.GRANTED
                    : missing("repository settings: " + action.id(), name);
        });
    }

    /**
     * Creating a repository. Its name and format are in the body, so the chain only turns away
     * who may not create any; {@link RepositoryAccess#requireMayCreate} looks at the rest.
     */
    public AuthorizationManager<RequestAuthorizationContext> creation(
            AuthorizationManager<RequestAuthorizationContext> notEnforced) {
        return rule(notEnforced, (caller, context) -> caller.isAccount()
                        && privileges.hasPermissionSomewhere(
                                caller.roles(), PrivilegeType.REPOSITORY_ADMIN, RepositoryAction.ADD)
                ? RepositoryAccessDecision.GRANTED
                : RepositoryAccessDecision.denied(
                        "You may not create repositories. That needs the permission 'repository settings: add'"));
    }

    // ── What they consist of ────────────────────────────────────────────

    private AuthorizationManager<RequestAuthorizationContext> rule(
            AuthorizationManager<RequestAuthorizationContext> notEnforced,
            BiFunction<Caller, RequestAuthorizationContext, RepositoryAccessDecision> enforced) {
        return (authentication, context) -> accessData.permissionsEnforced()
                ? enforced.apply(new Caller(authentication.get()), context)
                : notEnforced.authorize(authentication, context);
    }

    private RepositoryAccessDecision content(Caller caller, RequestAuthorizationContext context, String repository) {
        HttpServletRequest request = context.getRequest();
        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        if (HttpMethod.PUT.equals(method)) {
            return publish(caller, request, repository, true);
        }
        if (HttpMethod.POST.equals(method) || HttpMethod.PATCH.equals(method)) {
            return publish(caller, request, repository, false);
        }
        if (HttpMethod.DELETE.equals(method)) {
            return caller.isAccount() && caller.uses(RepositoryAction.DELETE, repository)
                    ? RepositoryAccessDecision.GRANTED
                    : missing("delete", repository);
        }
        return (caller.isAccount() || caller.isGuest()) && caller.uses(RepositoryAction.READ, repository)
                ? RepositoryAccessDecision.GRANTED
                : missing("read", repository);
    }

    /**
     * @param editSuffices whether {@code edit} alone allows this kind of upload. In Nexus it does
     *     for a PUT and for the upload form
     */
    private RepositoryAccessDecision publish(
            Caller caller, HttpServletRequest request, String repository, boolean editSuffices) {
        boolean edit = caller.isAccount() && caller.uses(RepositoryAction.EDIT, repository);
        boolean add = caller.isAccount() && caller.uses(RepositoryAction.ADD, repository);
        if (!add && !(edit && editSuffices)) {
            return missing("add", repository);
        }
        if (!edit) {
            UploadPermission.denyReplacing(request);
        }
        return RepositoryAccessDecision.GRANTED;
    }

    private RepositoryAccessDecision see(Caller caller, String repository) {
        return caller.isAccount()
                        && (caller.uses(RepositoryAction.BROWSE, repository)
                                || caller.uses(RepositoryAction.READ, repository))
                ? RepositoryAccessDecision.GRANTED
                : missing("browse", repository);
    }

    private AuthorizationManager<RequestAuthorizationContext> stored(
            RepositoryAction action,
            AuthorizationManager<RequestAuthorizationContext> notEnforced,
            Function<UUID, Optional<UUID>> repositoryOf) {
        return rule(notEnforced, (caller, context) -> {
            Optional<RepositoryEntity> repository = caller.isAccount()
                    ? uuid(context.getVariables().get(ID))
                            .flatMap(repositoryOf)
                            .flatMap(repositoryRepository::findById)
                    : Optional.empty();
            if (repository.isEmpty()) {
                // Nothing to protect: the controller answers 404.
                return caller.isAccount() ? RepositoryAccessDecision.GRANTED : missing(action.id(), null);
            }
            boolean allowed = action == RepositoryAction.DELETE
                    ? caller.uses(action, repository.get().getName())
                    : repositoryAccess.visibility().shownAs(repository.get()).isPresent();
            return allowed ? RepositoryAccessDecision.GRANTED : missing(action.id(), null);
        });
    }

    private static RepositoryAccessDecision missing(String permission, String repository) {
        return RepositoryAccessDecision.denied(repository == null
                ? "You do not have the permission '%s' for the repository this belongs to".formatted(permission)
                : "You do not have the permission '%s' for the repository '%s', or it does not exist"
                        .formatted(permission, repository));
    }

    /** Several values reach the controller as one, joined like this. */
    private static Optional<String> repositoryParameter(HttpServletRequest request) {
        String[] values = request.getParameterValues(REPOSITORY);
        return values == null ? Optional.empty() : Optional.of(String.join(",", values));
    }

    private static Optional<UUID> uuid(String value) {
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The role ids of a caller, without the prefix Spring Security wants. */
    static Set<String> rolesOf(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority != null && authority.startsWith(ROLE_PREFIX))
                .map(authority -> authority.substring(ROLE_PREFIX.length()))
                .collect(Collectors.toSet());
    }

    private final class Caller {

        private final Authentication authentication;
        private final Set<String> roles;

        Caller(Authentication authentication) {
            this.authentication = authentication;
            this.roles = authentication == null ? Set.of() : rolesOf(authentication);
        }

        Set<String> roles() {
            return roles;
        }

        boolean isGuest() {
            return authentication instanceof GuestAuthenticationToken;
        }

        boolean isAccount() {
            return authentication != null
                    && authentication.isAuthenticated()
                    && !(authentication instanceof AnonymousAuthenticationToken);
        }

        boolean uses(RepositoryAction action, String repository) {
            return has(PrivilegeType.REPOSITORY_VIEW, action, repository);
        }

        boolean has(PrivilegeType type, RepositoryAction action, String repository) {
            if (repository == null) {
                return false;
            }
            return privileges.hasPermission(
                    roles, type, action, accessData.formatOf(repository).orElse(null), repository);
        }
    }
}
