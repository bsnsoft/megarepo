package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.NetworkSettingsEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface NetworkSettingsJpaRepository extends JpaRepository<NetworkSettingsEntity, Integer> {

    /** For changing the row: two changes at the same time, on any instance, must not lose one. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM NetworkSettingsEntity s WHERE s.id = 1")
    Optional<NetworkSettingsEntity> findForUpdate();
}
