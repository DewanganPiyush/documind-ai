package com.documind.user;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Data access for {@link User}. Emails passed in must already be normalised ({@link EmailNormalizer}). */
public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByEmail(String normalisedEmail);

    boolean existsByEmail(String normalisedEmail);

    /** The JWT filter's per-request lookup: a single primary-key query, no password hash loaded. */
    @Query("""
            select new com.documind.user.AuthUserView(u.id, u.email, u.role, u.enabled, u.tokenVersion)
            from User u where u.id = :id
            """)
    Optional<AuthUserView> findAuthViewById(@Param("id") UUID id);

    /**
     * Revokes every token issued so far (logout). The increment happens in the database
     * ({@code token_version = token_version + 1}), so two concurrent revocations can never collapse into one.
     *
     * @return number of updated rows: 1, or 0 if the user doesn't exist
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.tokenVersion = u.tokenVersion + 1, u.updatedAt = :now where u.id = :id")
    int incrementTokenVersion(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * Password change: the new hash and the token-version increment in one statement, so it is impossible to
     * change the password without revoking existing tokens (docs/architecture.md §2.5.1).
     *
     * @return number of updated rows: 1, or 0 if the user doesn't exist
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update User u
            set u.passwordHash = :passwordHash, u.tokenVersion = u.tokenVersion + 1, u.updatedAt = :now
            where u.id = :id
            """)
    int updatePasswordAndIncrementTokenVersion(@Param("id") UUID id, @Param("passwordHash") String passwordHash,
            @Param("now") Instant now);
}
