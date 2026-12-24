package com.documind.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A user account, mapped to the {@code users} table from {@code V1__init_schema.sql}
 * (docs/database-design.md). Flyway owns the schema; Hibernate only validates the mapping at startup.
 *
 * <p>Design choices:
 * <ul>
 *   <li>No public setters. New accounts are created through {@link #newUser}; security-relevant changes
 *       (password, token version) are done with atomic SQL updates in {@link UserRepository}, so concurrent
 *       requests can't overwrite each other.</li>
 *   <li>{@link #toString()} never includes the password hash.</li>
 *   <li>The email is expected to be normalised already (see {@link EmailNormalizer}).</li>
 * </ul>
 */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "token_version", nullable = false)
    private int tokenVersion;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Required by JPA. */
    protected User() {
    }

    private User(String email, String passwordHash, String fullName, Role role) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.fullName = fullName;
        this.role = role;
        this.enabled = true;
        this.tokenVersion = 0;
    }

    /**
     * A new, enabled account with token version 0.
     *
     * @param normalisedEmail email already normalised with {@link EmailNormalizer}
     * @param passwordHash    BCrypt hash, never the plain password
     */
    public static User newUser(String normalisedEmail, String passwordHash, String fullName, Role role) {
        return new User(normalisedEmail, passwordHash, fullName, role);
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getFullName() {
        return fullName;
    }

    public Role getRole() {
        return role;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getTokenVersion() {
        return tokenVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public String toString() {
        return "User[id=" + id + ", role=" + role + ", enabled=" + enabled + "]";
    }
}
