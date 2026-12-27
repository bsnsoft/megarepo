package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.NpmDistTagEntity;
import de.bsnsoft.megarepo.database.entity.NpmDistTagId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
public interface NpmDistTagJpaRepository extends JpaRepository<NpmDistTagEntity, NpmDistTagId> {

    List<NpmDistTagEntity> findByRepositoryIdAndPackageNameOrderByTag(UUID repositoryId, String packageName);

    /**
     * Points a tag at a version, whether or not the tag exists. One statement, so two
     * publishes moving the same tag at once end with one of them rather than an error.
     */
    @Transactional
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO npm_dist_tags (repository_id, package_name, tag, component_id, updated_at)
            VALUES (:repositoryId, :packageName, :tag, :componentId, NOW())
            ON CONFLICT (repository_id, package_name, tag)
            DO UPDATE SET component_id = EXCLUDED.component_id, updated_at = EXCLUDED.updated_at
            """)
    void point(
            @Param("repositoryId") UUID repositoryId,
            @Param("packageName") String packageName,
            @Param("tag") String tag,
            @Param("componentId") UUID componentId);

    @Transactional
    @Modifying
    @Query("DELETE FROM NpmDistTagEntity t WHERE t.repositoryId = :repositoryId "
            + "AND t.packageName = :packageName AND t.tag = :tag")
    int remove(
            @Param("repositoryId") UUID repositoryId,
            @Param("packageName") String packageName,
            @Param("tag") String tag);
}
