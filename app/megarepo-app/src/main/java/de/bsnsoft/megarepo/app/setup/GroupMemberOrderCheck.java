package de.bsnsoft.megarepo.app.setup;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryConfigService;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.repository.group.GroupMemberResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Warns about groups that ask a proxy before a hosted repository.
 *
 * <p>The first member that has an artifact answers. With the proxy in front, a package
 * that a stranger publishes to a public registry under the name of an internal one is
 * delivered instead of the internal one. MegaRepo set its default groups up that way
 * before 0.11.0.
 *
 * <p>It only warns. The order also decides which of two versions of a package a build
 * gets, so changing it is up to the administrator.
 */
@Component
public class GroupMemberOrderCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GroupMemberOrderCheck.class);

    private final RepositoryConfigService repositories;
    private final GroupMemberResolver groupMemberResolver;

    public GroupMemberOrderCheck(RepositoryConfigService repositories, GroupMemberResolver groupMemberResolver) {
        this.repositories = repositories;
        this.groupMemberResolver = groupMemberResolver;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (RepositoryConfig repository : repositories.getAllRepositories()) {
            if (repository.type() == RepositoryType.GROUP) {
                check(repository);
            }
        }
    }

    private void check(RepositoryConfig group) {
        List<RepositoryConfig> members = groupMemberResolver.resolveMembers(group);
        List<String> hostedBehindAProxy = members.stream()
                .dropWhile(member -> member.type() != RepositoryType.PROXY)
                .filter(member -> member.type() == RepositoryType.HOSTED)
                .map(RepositoryConfig::name)
                .toList();
        if (!hostedBehindAProxy.isEmpty()) {
            log.warn("Group '{}' asks a proxy before the hosted {}: a public package with the name of an "
                            + "internal one is delivered instead of it. Move the hosted repositories to the top, see "
                            + "\"Hosted Repositories First in Groups\" in docs/upgrade-guide.md.",
                    group.name(), String.join(", ", hostedBehindAProxy));
        }
    }
}
