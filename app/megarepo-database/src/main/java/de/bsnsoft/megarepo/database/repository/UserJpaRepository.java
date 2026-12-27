package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface UserJpaRepository extends JpaRepository<UserEntity, String> {

    long countByStatus(String status);

    /**
     * Reads a user and holds its row until the surrounding transaction ends, so that
     * a decision based on the current password cannot be made twice at the same time
     * by two instances.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserEntity u WHERE u.userId = :userId")
    Optional<UserEntity> findForUpdate(@Param("userId") String userId);
}
