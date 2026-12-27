package de.bsnsoft.megarepo.security.rbac;

import com.google.common.base.Ticker;
import de.bsnsoft.megarepo.database.entity.PrivilegeEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryPermissionSettingsEntity;
import de.bsnsoft.megarepo.database.entity.UserEntity;
import de.bsnsoft.megarepo.database.repository.PrivilegeJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryPermissionSettingsJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoleJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoleJpaRepository.RoleItem;
import de.bsnsoft.megarepo.database.repository.UserJpaRepository;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@link AccessData} on tables that a test fills, with a clock it moves. */
public final class AccessFixture {

    private record Item(String roleId, String item) implements RoleItem {
        @Override
        public String getRoleId() {
            return roleId;
        }

        @Override
        public String getItem() {
            return item;
        }
    }

    public final RepositoryPermissionSettingsJpaRepository settingsRepository =
            mock(RepositoryPermissionSettingsJpaRepository.class);
    public final RoleJpaRepository roleRepository = mock(RoleJpaRepository.class);
    public final PrivilegeJpaRepository privilegeRepository = mock(PrivilegeJpaRepository.class);
    public final UserJpaRepository userRepository = mock(UserJpaRepository.class);
    public final RepositoryJpaRepository repositoryRepository = mock(RepositoryJpaRepository.class);

    private final RepositoryPermissionSettingsEntity settings = new RepositoryPermissionSettingsEntity();
    private final List<RoleItem> privilegesOfRoles = new ArrayList<>();
    private final List<RoleItem> nestedRoles = new ArrayList<>();
    private final List<PrivilegeEntity> privileges = new ArrayList<>();
    private final Map<String, UserEntity> users = new HashMap<>();
    private final Map<String, RepositoryEntity> repositories = new HashMap<>();
    private long nanos;

    public AccessFixture() {
        settings.setEnforced(true);
        when(settingsRepository.findById(anyInt())).thenAnswer(call -> Optional.of(settings));
        when(roleRepository.findAllPrivileges()).thenAnswer(call -> List.copyOf(privilegesOfRoles));
        when(roleRepository.findAllNestedRoles()).thenAnswer(call -> List.copyOf(nestedRoles));
        when(privilegeRepository.findAll()).thenAnswer(call -> List.copyOf(privileges));
        when(userRepository.findById(anyString()))
                .thenAnswer(call -> Optional.ofNullable(users.get(call.<String>getArgument(0))));
        when(repositoryRepository.findByName(anyString()))
                .thenAnswer(call -> Optional.ofNullable(repositories.get(call.<String>getArgument(0))));
        when(repositoryRepository.findAll()).thenAnswer(call -> List.copyOf(repositories.values()));
        when(repositoryRepository.findById(any())).thenAnswer(call -> repositories.values().stream()
                .filter(repo -> repo.getId().equals(call.getArgument(0)))
                .findFirst());
    }

    public AccessData accessData() {
        return new AccessData(
                settingsRepository, roleRepository, privilegeRepository, userRepository, repositoryRepository,
                new Ticker() {
                    @Override
                    public long read() {
                        return nanos;
                    }
                });
    }

    public void pass(Duration time) {
        nanos += time.toNanos();
    }

    public void enforced(boolean enforced) {
        settings.setEnforced(enforced);
    }

    public void role(String id, String... privilegeNames) {
        withdraw(id);
        for (String privilege : privilegeNames) {
            privilegesOfRoles.add(new Item(id, privilege));
        }
    }

    public void withdraw(String roleId) {
        privilegesOfRoles.removeIf(item -> item.getRoleId().equals(roleId));
    }

    public void nest(String parent, String child) {
        nestedRoles.add(new Item(parent, child));
    }

    public void privilege(String name, String type, Map<String, Object> properties) {
        var privilege = new PrivilegeEntity();
        privilege.setName(name);
        privilege.setType(type);
        privilege.setProperties(properties);
        privileges.add(privilege);
    }

    public UserEntity user(String id, String... roles) {
        var user = new UserEntity();
        user.setUserId(id);
        user.setRoles(Set.of(roles));
        users.put(id, user);
        return user;
    }

    public void deleteUser(String id) {
        users.remove(id);
    }

    public RepositoryEntity repository(String name, String format) {
        var repository = new RepositoryEntity();
        repository.setId(UUID.randomUUID());
        repository.setName(name);
        repository.setFormat(format);
        repositories.put(name, repository);
        return repository;
    }
}
