package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.RepositoryPermissionSettingsEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface RepositoryPermissionSettingsJpaRepository
        extends JpaRepository<RepositoryPermissionSettingsEntity, Integer> {
}
