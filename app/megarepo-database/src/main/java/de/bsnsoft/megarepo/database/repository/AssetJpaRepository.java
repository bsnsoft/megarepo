package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.AssetEntity;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AssetJpaRepository extends JpaRepository<AssetEntity, UUID> {

    Optional<AssetEntity> findByRepositoryIdAndPath(UUID repositoryId, String path);

    List<AssetEntity> findByRepositoryIdAndPathIn(UUID repositoryId, Collection<String> paths);

    Page<AssetEntity> findByRepositoryId(UUID repositoryId, Pageable pageable);

    List<AssetEntity> findAllByRepositoryId(UUID repositoryId);

    Page<AssetEntity> findByComponentId(UUID componentId, Pageable pageable);

    long countByRepositoryId(UUID repositoryId);

    @Query("SELECT SUM(a.size) FROM AssetEntity a WHERE a.repositoryId = :repoId")
    Long sumSizeByRepositoryId(@Param("repoId") UUID repositoryId);

    @Query("SELECT MIN(a.createdAt) FROM AssetEntity a WHERE a.repositoryId = :repoId")
    Instant findOldestCreatedAtByRepositoryId(@Param("repoId") UUID repositoryId);

    @Query("SELECT MAX(a.createdAt) FROM AssetEntity a WHERE a.repositoryId = :repoId")
    Instant findNewestCreatedAtByRepositoryId(@Param("repoId") UUID repositoryId);

    List<AssetEntity> findByRepositoryIdAndPathStartingWith(UUID repositoryId, String pathPrefix);

    List<AssetEntity> findByRepositoryIdAndChecksumSha256(UUID repositoryId, String checksumSha256);

    /** The blobs most recently written to a blob store, as {@code store@id}, newest first. */
    @Query("SELECT a.blobRef FROM AssetEntity a WHERE a.blobRef IS NOT NULL AND a.repositoryId IN "
            + "(SELECT r.id FROM RepositoryEntity r WHERE r.blobStoreName = :blobStoreName) "
            + "ORDER BY a.lastModified DESC")
    List<String> findNewestBlobRefs(@Param("blobStoreName") String blobStoreName, Limit limit);

    @Query("SELECT COALESCE(SUM(a.size), 0) FROM AssetEntity a")
    long sumTotalSize();

    @Query("SELECT COUNT(a) FROM AssetEntity a WHERE a.repositoryId IN "
            + "(SELECT r.id FROM RepositoryEntity r WHERE r.blobStoreName = :blobStoreName)")
    long countByBlobStoreName(@Param("blobStoreName") String blobStoreName);

    @Query("SELECT COALESCE(SUM(a.size), 0) FROM AssetEntity a WHERE a.repositoryId IN "
            + "(SELECT r.id FROM RepositoryEntity r WHERE r.blobStoreName = :blobStoreName)")
    long sumSizeByBlobStoreName(@Param("blobStoreName") String blobStoreName);

    /** The first assets of a repository in path order; continue with {@link #findNextByPath}. */
    List<AssetEntity> findByRepositoryIdOrderByPath(UUID repositoryId, Limit limit);

    /**
     * The assets that follow {@code path}. Unlike numbered pages, this visits every asset
     * even if some of those already seen are deleted on the way.
     */
    @Query("SELECT a FROM AssetEntity a WHERE a.repositoryId = :repositoryId AND a.path > :path ORDER BY a.path")
    List<AssetEntity> findNextByPath(
            @Param("repositoryId") UUID repositoryId, @Param("path") String path, Limit limit);

    /** Whether any asset, in whatever repository, still uses this blob. */
    boolean existsByBlobRef(String blobRef);

    /**
     * Deletes an asset if it still has the content the caller has seen. If somebody has
     * uploaded a new version in the meantime, it is left alone.
     *
     * @return 1 if the asset was deleted, 0 if not
     */
    @Modifying
    @Transactional
    @Query("DELETE FROM AssetEntity a WHERE a.id = :id AND a.blobRef IS NOT DISTINCT FROM :blobRef"
            + " AND a.updatedAt = :updatedAt")
    int deleteIfUnchanged(
            @Param("id") UUID id, @Param("blobRef") String blobRef, @Param("updatedAt") Instant updatedAt);

    /**
     * Notes that assets were downloaded, at most once a day for each of them.
     *
     * <p>Writes this one column only. A download that saved the whole entity would also
     * write back the blob it has read, and undo an upload that happened in between.
     *
     * <p>Rows locked by somebody else are skipped instead of waited for: their
     * next download is noted.
     */
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE assets SET last_downloaded = now()
            WHERE id IN (
                SELECT id FROM assets
                WHERE id IN (:ids)
                  AND (last_downloaded IS NULL OR last_downloaded < now() - INTERVAL '1 day')
                FOR UPDATE SKIP LOCKED)
            """, nativeQuery = true)
    int markDownloaded(@Param("ids") Collection<UUID> ids);
}
