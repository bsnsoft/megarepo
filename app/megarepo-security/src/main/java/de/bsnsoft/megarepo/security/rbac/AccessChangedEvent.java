package de.bsnsoft.megarepo.security.rbac;

/**
 * An account, a role or the permission switch was changed. Published inside the transaction
 * that changes it; {@link AccessData} forgets what it knows once that is committed.
 */
public record AccessChangedEvent() {}
