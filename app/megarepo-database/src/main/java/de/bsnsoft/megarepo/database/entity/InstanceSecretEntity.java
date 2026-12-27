package de.bsnsoft.megarepo.database.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A secret this installation generated for itself, shared by all instances on the
 * same database. Read-only from JPA's point of view: rows are written with
 * {@code InstanceSecretJpaRepository.insertIfAbsent}, never updated.
 *
 * <p>No {@code toString}, on purpose — the value must not reach a log.
 */
@Entity
@Table(name = "instance_secrets")
public class InstanceSecretEntity {

    @Id
    @Column(name = "name", length = 100)
    private String name;

    @Column(name = "value", nullable = false, columnDefinition = "text")
    private String value;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    public InstanceSecretEntity() {
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
