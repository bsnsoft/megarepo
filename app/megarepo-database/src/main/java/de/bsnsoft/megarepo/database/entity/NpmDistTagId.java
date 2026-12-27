package de.bsnsoft.megarepo.database.entity;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

public class NpmDistTagId implements Serializable {

    private UUID repositoryId;
    private String packageName;
    private String tag;

    public NpmDistTagId() {
    }

    public NpmDistTagId(UUID repositoryId, String packageName, String tag) {
        this.repositoryId = repositoryId;
        this.packageName = packageName;
        this.tag = tag;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        NpmDistTagId that = (NpmDistTagId) o;
        return Objects.equals(repositoryId, that.repositoryId)
                && Objects.equals(packageName, that.packageName)
                && Objects.equals(tag, that.tag);
    }

    @Override
    public int hashCode() {
        return Objects.hash(repositoryId, packageName, tag);
    }
}
