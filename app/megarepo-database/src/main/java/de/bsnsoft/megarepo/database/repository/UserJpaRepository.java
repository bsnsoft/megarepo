package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.UserEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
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

    /** The same for several accounts, always in the same order. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserEntity u WHERE u.userId IN :userIds ORDER BY u.userId")
    List<UserEntity> findAllForUpdate(@Param("userIds") Collection<String> userIds);

    /** An account without its roles and its password. */
    interface AccountName {
        String getUserId();

        String getSource();

        String getStatus();
    }

    @Query("SELECT u.userId AS userId, u.source AS source, u.status AS status FROM UserEntity u ORDER BY u.userId")
    List<AccountName> findAllNames();

    /** A role an account has from its groups in a directory. */
    interface DirectoryRole {
        String getUserId();

        String getRoleId();
    }

    @Query(value = "SELECT user_id AS \"userId\", role_id AS \"roleId\" FROM directory_roles WHERE confirmed "
            + "ORDER BY role_id", nativeQuery = true)
    List<DirectoryRole> findDirectoryRoles();

    /** Forgets where roles came from that the account does not have any more. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            DELETE FROM directory_roles d
            WHERE d.user_id = :userId
              AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = d.user_id AND r.role_id = d.role_id)
            """, nativeQuery = true)
    void forgetDirectoryRolesNotHeld(@Param("userId") String userId);
}
