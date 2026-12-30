package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public interface ComponentJpaRepository extends JpaRepository<ComponentEntity, UUID> {

    Optional<ComponentEntity> findByRepositoryIdAndNamespaceAndNameAndVersion(
            UUID repositoryId, String namespace, String name, String version);

    Page<ComponentEntity> findByRepositoryId(UUID repositoryId, Pageable pageable);

    @org.springframework.data.jpa.repository.Query(
            "SELECT c FROM ComponentEntity c WHERE c.repositoryId = :repositoryId "
                    + "AND (LOWER(c.name) LIKE LOWER(CONCAT('%', :filter, '%')) "
                    + "OR LOWER(c.namespace) LIKE LOWER(CONCAT('%', :filter, '%')) "
                    + "OR LOWER(c.version) LIKE LOWER(CONCAT('%', :filter, '%')))")
    Page<ComponentEntity> findByRepositoryIdAndFilter(
            @org.springframework.data.repository.query.Param("repositoryId") UUID repositoryId,
            @org.springframework.data.repository.query.Param("filter") String filter,
            Pageable pageable);

    Page<ComponentEntity> findByRepositoryIdIn(List<UUID> repositoryIds, Pageable pageable);

    @org.springframework.data.jpa.repository.Query(
            "SELECT c FROM ComponentEntity c WHERE c.repositoryId IN :repositoryIds "
                    + "AND (LOWER(c.name) LIKE LOWER(CONCAT('%', :filter, '%')) "
                    + "OR LOWER(c.namespace) LIKE LOWER(CONCAT('%', :filter, '%')) "
                    + "OR LOWER(c.version) LIKE LOWER(CONCAT('%', :filter, '%')))")
    Page<ComponentEntity> findByRepositoryIdInAndFilter(
            @org.springframework.data.repository.query.Param("repositoryIds") List<UUID> repositoryIds,
            @org.springframework.data.repository.query.Param("filter") String filter,
            Pageable pageable);

    List<ComponentEntity> findByRepositoryIdAndNamespaceAndName(UUID repositoryId, String namespace, String name);

    /** Only the versions: there can be thousands, and nobody needs the attributes of all of them. */
    @Query("SELECT c.version FROM ComponentEntity c "
            + "WHERE c.repositoryId = :repositoryId AND c.namespace = :namespace AND c.name = :name")
    Set<String> findVersions(
            @Param("repositoryId") UUID repositoryId, @Param("namespace") String namespace, @Param("name") String name);

    /** Each name once, however many versions there are. */
    @Query("SELECT DISTINCT c.name FROM ComponentEntity c WHERE c.repositoryId = :repositoryId ORDER BY c.name")
    List<String> findNames(@Param("repositoryId") UUID repositoryId);

    /** The names of those that {@link #findByRepositoryIdAndFilter} finds. */
    @Query("SELECT DISTINCT c.name FROM ComponentEntity c WHERE c.repositoryId = :repositoryId "
            + "AND (LOWER(c.name) LIKE LOWER(CONCAT('%', :filter, '%')) "
            + "OR LOWER(c.namespace) LIKE LOWER(CONCAT('%', :filter, '%')) "
            + "OR LOWER(c.version) LIKE LOWER(CONCAT('%', :filter, '%'))) ORDER BY c.name")
    List<String> findNames(@Param("repositoryId") UUID repositoryId, @Param("filter") String filter);

    /** @param pattern a regular expression of PostgreSQL. Upper and lower case are the same */
    @Query(nativeQuery = true, value = """
            SELECT DISTINCT name FROM components WHERE repository_id = :repositoryId AND name ~* :pattern
            """)
    List<String> findNamesLike(@Param("repositoryId") UUID repositoryId, @Param("pattern") String pattern);

    List<ComponentEntity> findByRepositoryIdAndNameIn(UUID repositoryId, Collection<String> names);

    /** All versions of a component but the {@code keep} that were created last, for every component. */
    @Query(nativeQuery = true, value = """
            SELECT id FROM (
                SELECT id, row_number() OVER (PARTITION BY namespace, name ORDER BY created_at DESC, id) AS position
                FROM components WHERE repository_id = :repositoryId) AS versions
            WHERE position > :keep
            """)
    Set<UUID> findSurplusVersions(@Param("repositoryId") UUID repositoryId, @Param("keep") int keep);

    boolean existsByRepositoryIdAndNamespace(UUID repositoryId, String namespace);

    boolean existsByRepositoryIdAndNamespaceAndName(UUID repositoryId, String namespace, String name);

    boolean existsByRepositoryIdAndNamespaceAndNameAndVersion(
            UUID repositoryId, String namespace, String name, String version);

    long countByRepositoryId(UUID repositoryId);

    /**
     * Adds attributes to a component unless {@code marker} is already among them.
     *
     * <p>One statement instead of load, change and save: a publish may replace the attributes
     * of the same component at the same time, and what the publish wrote has to win.
     *
     * @param json the attributes to add, as a JSON object
     * @return 1 if they were added, 0 if {@code marker} was there or the component is gone
     */
    @Transactional
    @Modifying
    @Query(nativeQuery = true, value = """
            UPDATE components SET attributes = attributes || CAST(:json AS jsonb)
            WHERE id = :id AND NOT jsonb_exists(attributes, :marker)
            """)
    int addAttributesIfAbsent(
            @Param("id") UUID id, @Param("marker") String marker, @Param("json") String json);

    /** Sets attributes of a component and leaves its other attributes alone. */
    @Transactional
    @Modifying
    @Query(nativeQuery = true, value = """
            UPDATE components SET attributes = attributes || CAST(:json AS jsonb), updated_at = NOW()
            WHERE id = :id
            """)
    int mergeAttributes(@Param("id") UUID id, @Param("json") String json);

    /**
     * Versions in hosted npm repositories whose manifest has not been read from the tarball yet,
     * in id order after {@code after}.
     */
    @Query(nativeQuery = true, value = """
            SELECT c.* FROM components c
            JOIN repositories r ON r.id = c.repository_id
            WHERE r.format = 'npm' AND upper(r.type) = 'HOSTED'
              AND NOT jsonb_exists_any(c.attributes, ARRAY['manifest', 'manifestError'])
              AND c.id > :after
            ORDER BY c.id LIMIT :limit
            """)
    List<ComponentEntity> findHostedNpmWithoutManifest(@Param("after") UUID after, @Param("limit") int limit);

    /**
     * Paged scan for the CPE/purl comparison report.
     *
     * <p>Returns a {@link List} rather than a {@link Page} on purpose: Spring
     * Data issues a {@code COUNT(*)} alongside every full {@code Page}, and the
     * report walks the whole table. On a large instance that would be one
     * sequential count per batch for a total this caller does not need — it
     * stops when a batch comes back short. The {@code IdNotNull} predicate is
     * always true and exists only because a derived query needs one.
     */
    List<ComponentEntity> findAllByIdNotNull(Pageable pageable);

    /** The same scan restricted to a set of repositories. */
    List<ComponentEntity> findAllByRepositoryIdIn(List<UUID> repositoryIds, Pageable pageable);
}
