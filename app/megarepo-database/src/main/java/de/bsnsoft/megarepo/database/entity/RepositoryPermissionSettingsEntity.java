package de.bsnsoft.megarepo.database.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** Whether the privileges of roles are enforced for repositories. One row, written by V25. */
@Entity
@Table(name = "repository_permission_settings")
public class RepositoryPermissionSettingsEntity {

    public static final Integer ID = 1;

    @Id
    @Column(name = "id")
    private Integer id = ID;

    @Column(name = "enforced", nullable = false)
    private boolean enforced;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "updated_by", length = 200)
    private String updatedBy;

    public Integer getId() {
        return id;
    }

    public boolean isEnforced() {
        return enforced;
    }

    public void setEnforced(boolean enforced) {
        this.enforced = enforced;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }
}
