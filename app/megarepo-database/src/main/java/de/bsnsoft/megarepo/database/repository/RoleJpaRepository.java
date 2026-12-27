package de.bsnsoft.megarepo.database.repository;

import de.bsnsoft.megarepo.database.entity.RoleEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface RoleJpaRepository extends JpaRepository<RoleEntity, String> {

    /** One entry of a collection of a role: a privilege, or a nested role. */
    interface RoleItem {
        String getRoleId();

        String getItem();
    }

    /** The privileges of all roles in one query. Loading the entities takes two per role. */
    @Query("SELECT r.id AS roleId, p AS item FROM RoleEntity r JOIN r.privileges p")
    List<RoleItem> findAllPrivileges();

    /** The nested roles of all roles in one query. */
    @Query("SELECT r.id AS roleId, n AS item FROM RoleEntity r JOIN r.nestedRoles n")
    List<RoleItem> findAllNestedRoles();
}
