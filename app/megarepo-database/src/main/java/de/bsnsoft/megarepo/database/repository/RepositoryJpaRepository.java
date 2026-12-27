package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public interface RepositoryJpaRepository extends JpaRepository<RepositoryEntity, UUID> {

    Optional<RepositoryEntity> findByName(String name);

    List<RepositoryEntity> findByFormat(String format);

    List<RepositoryEntity> findByType(String type);

    List<RepositoryEntity> findByBlobStoreNameOrderByName(String blobStoreName);

    /** The blob stores that hosted and proxy repositories write to. Groups store nothing. */
    @Query("SELECT DISTINCT r.blobStoreName FROM RepositoryEntity r WHERE UPPER(r.type) <> 'GROUP'")
    Set<String> findBlobStoreNamesInUse();
}
