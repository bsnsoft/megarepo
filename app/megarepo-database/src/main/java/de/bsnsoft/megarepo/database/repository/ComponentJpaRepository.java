package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.database.entity.ComponentEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ComponentJpaRepository extends JpaRepository<ComponentEntity, UUID> {

    Optional<ComponentEntity> findByRepositoryIdAndNamespaceAndNameAndVersion(
            UUID repositoryId, String namespace, String name, String version);

    /**
     * The component with these coordinates, created if there is none yet. Safe to
     * call from any number of requests at once: they all get the same row.
     *
     * <p>Use this instead of a lookup followed by {@code save}. The files of a new
     * version are typically requested together — POM and JAR, the wheels of a
     * release — and with lookup-then-save every one of those requests misses the
     * lookup and inserts.
     *
     * <p>The retry covers a component that is deleted (cleanup, management API)
     * between the insert that gave way to it and the read that follows.
     */
    default ComponentEntity findOrCreate(
            UUID repositoryId, String format, String namespace, String name, String version) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<ComponentEntity> existing =
                    findByRepositoryIdAndNamespaceAndNameAndVersion(repositoryId, namespace, name, version);
            if (existing.isPresent()) {
                return existing.get();
            }
            insertIfAbsent(repositoryId, format, namespace, name, version);
        }
        return findByRepositoryIdAndNamespaceAndNameAndVersion(repositoryId, namespace, name, version)
                .orElseThrow(() -> new MegaRepoException(
                        "Component %s:%s:%s was deleted repeatedly while it was being created"
                                .formatted(namespace, name, version)));
    }

    /**
     * Inserts the component unless its coordinates are taken, and reports whether
     * it did. A concurrent insert of the same coordinates is waited for, not
     * reported as an error. Callers want {@link #findOrCreate}.
     *
     * @return 1 if the row was inserted, 0 if the coordinates already existed
     */
    @Transactional
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO components (repository_id, format, namespace, name, version)
            VALUES (:repositoryId, :format, CAST(:namespace AS varchar), :name, :version)
            ON CONFLICT DO NOTHING
            """)
    int insertIfAbsent(
            @Param("repositoryId") UUID repositoryId,
            @Param("format") String format,
            @Param("namespace") String namespace,
            @Param("name") String name,
            @Param("version") String version);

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
