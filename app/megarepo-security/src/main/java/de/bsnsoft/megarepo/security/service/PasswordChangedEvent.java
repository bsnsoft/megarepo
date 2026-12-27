package de.bsnsoft.megarepo.security.service;

/**
 * A local account got a new password through {@link UserService}. Published inside the
 * transaction that changes it; listeners that must not act on a change that is rolled
 * back afterwards use {@code @TransactionalEventListener}.
 */
public record PasswordChangedEvent(String userId) {}
