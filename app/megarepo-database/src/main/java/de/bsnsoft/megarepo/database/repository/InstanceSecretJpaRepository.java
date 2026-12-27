package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.InstanceSecretEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public interface InstanceSecretJpaRepository extends JpaRepository<InstanceSecretEntity, String> {

    /**
     * Stores {@code value} unless the secret already exists.
     *
     * <p>The database decides who wins, so two instances starting at the same
     * moment end up with one value: the second insert waits for the first to
     * commit and then does nothing. Read the row back afterwards instead of
     * assuming the own value was stored.
     *
     * @return 1 if this call stored the value, 0 if there already was one
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO instance_secrets (name, value) VALUES (:name, :value)
            ON CONFLICT (name) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("name") String name, @Param("value") String value);
}
