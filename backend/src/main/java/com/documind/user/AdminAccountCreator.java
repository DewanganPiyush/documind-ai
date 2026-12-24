package com.documind.user;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Separate Spring bean whose single {@link Transactional} method inserts the initial {@code ADMIN} account.
 *
 * <p>Keeping this in its own bean ensures Spring's transaction proxy wraps the call (self-invocation inside
 * {@link AdminSeeder} would bypass {@code @Transactional}) and keeps the transaction boundary strictly inside
 * this method: if {@code saveAndFlush} hits a unique-email constraint violation during a concurrent startup race,
 * this transaction rolls back and ends cleanly before {@link AdminSeeder} inspects the exception.
 */
@Service
public class AdminAccountCreator {

    public static final String DEFAULT_FULL_NAME = "Administrator";

    private final UserRepository users;

    public AdminAccountCreator(UserRepository users) {
        this.users = users;
    }

    /**
     * Persists a new enabled {@code ADMIN} account and flushes immediately so any constraint violation is raised
     * inside this transaction.
     *
     * @param normalisedEmail email already normalised with {@link EmailNormalizer}
     * @param passwordHash    BCrypt (cost 10) hash, never the plain password
     * @return the persisted user
     */
    @Transactional
    public User create(String normalisedEmail, String passwordHash) {
        User admin = User.newUser(normalisedEmail, passwordHash, DEFAULT_FULL_NAME, Role.ADMIN);
        return users.saveAndFlush(admin);
    }
}
