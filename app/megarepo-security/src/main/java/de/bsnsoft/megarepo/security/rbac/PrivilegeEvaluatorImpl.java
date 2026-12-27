package de.bsnsoft.megarepo.security.rbac;

import de.bsnsoft.megarepo.core.security.PrivilegeEvaluator;
import de.bsnsoft.megarepo.core.security.PrivilegeType;
import de.bsnsoft.megarepo.core.security.RepositoryAction;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

@Component
public class PrivilegeEvaluatorImpl implements PrivilegeEvaluator {

    /** May do everything, whatever privileges are stored for it. */
    public static final String ADMIN_ROLE = "nx-admin";

    private final AccessData accessData;

    public PrivilegeEvaluatorImpl(AccessData accessData) {
        this.accessData = accessData;
    }

    @Override
    public boolean hasPermission(
            Collection<String> roleIds,
            PrivilegeType type,
            RepositoryAction action,
            String format,
            String repositoryName) {
        return anyGrant(roleIds, grant -> grant.covers(type, action, format, repositoryName));
    }

    @Override
    public boolean hasPermissionSomewhere(Collection<String> roleIds, PrivilegeType type, RepositoryAction action) {
        return anyGrant(roleIds, grant -> grant.covers(type, action));
    }

    private boolean anyGrant(Collection<String> roleIds, Predicate<Grant> condition) {
        if (roleIds.contains(ADMIN_ROLE)) {
            return true;
        }
        Map<String, Set<Grant>> grants = accessData.grantsByRole();
        return roleIds.stream().anyMatch(role -> grants.getOrDefault(role, Set.of()).stream().anyMatch(condition));
    }
}
