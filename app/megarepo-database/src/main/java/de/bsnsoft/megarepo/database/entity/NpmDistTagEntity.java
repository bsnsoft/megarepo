package de.bsnsoft.megarepo.database.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * An npm dist-tag of a hosted package, pointing at one published version.
 *
 * <p>Rows disappear with the version they point at ({@code ON DELETE CASCADE}).
 */
@Entity
@Table(name = "npm_dist_tags")
@IdClass(NpmDistTagId.class)
public class NpmDistTagEntity {

    @Id
    @Column(name = "repository_id", nullable = false)
    private UUID repositoryId;

    @Id
    @Column(name = "package_name", nullable = false, length = 1001)
    private String packageName;

    @Id
    @Column(name = "tag", nullable = false, length = 200)
    private String tag;

    @Column(name = "component_id", nullable = false)
    private UUID componentId;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public NpmDistTagEntity() {
    }

    public NpmDistTagEntity(UUID repositoryId, String packageName, String tag, UUID componentId) {
        this.repositoryId = repositoryId;
        this.packageName = packageName;
        this.tag = tag;
        this.componentId = componentId;
        this.updatedAt = Instant.now();
    }

    public UUID getRepositoryId() {
        return repositoryId;
    }

    public String getPackageName() {
        return packageName;
    }

    public String getTag() {
        return tag;
    }

    public UUID getComponentId() {
        return componentId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
