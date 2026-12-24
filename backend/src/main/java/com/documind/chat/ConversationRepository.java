package com.documind.chat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ownership-scoped data access for {@link Conversation}. Every lookup and mutation requires {@code userId} so
 * callers cannot access another user's conversation by ID alone.
 */
public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Optional<Conversation> findByIdAndUserId(UUID id, UUID userId);

    Page<Conversation> findByUserId(UUID userId, Pageable pageable);

    long countByUserId(UUID userId);

    List<Conversation> findTop5ByUserIdOrderByUpdatedAtDescIdAsc(UUID userId);

    /**
     * Ownership-scoped delete. Child {@code chat_messages} are removed by PostgreSQL {@code ON DELETE CASCADE}.
     *
     * @return number of deleted rows (1 if deleted, 0 if missing or owned by another user)
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from Conversation c where c.id = :id and c.userId = :userId")
    int deleteByIdAndUserId(@Param("id") UUID id, @Param("userId") UUID userId);

    /**
     * Optimistic-concurrency guard: advances {@code updated_at} monotonically only when the conversation still
     * belongs to {@code userId} and has not been modified since {@code expectedUpdatedAt}.
     *
     * @return 1 if updated, 0 if missing, wrong owner, or modified concurrently
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE conversations
            SET    updated_at = GREATEST(clock_timestamp(), CAST(:expectedUpdatedAt AS timestamptz) + interval '1 microsecond')
            WHERE  id = :id
              AND  user_id = :userId
              AND  updated_at = CAST(:expectedUpdatedAt AS timestamptz)
            """, nativeQuery = true)
    int advanceUpdatedAtIfUnchanged(@Param("id") UUID id, @Param("userId") UUID userId,
            @Param("expectedUpdatedAt") Instant expectedUpdatedAt);

    /**
     * Same optimistic-concurrency guard as {@link #advanceUpdatedAtIfUnchanged}, also setting the conversation
     * title atomically (for auto-titling on the first message).
     *
     * @return 1 if updated, 0 if missing, wrong owner, or modified concurrently
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE conversations
            SET    title = :title,
                   updated_at = GREATEST(clock_timestamp(), CAST(:expectedUpdatedAt AS timestamptz) + interval '1 microsecond')
            WHERE  id = :id
              AND  user_id = :userId
              AND  updated_at = CAST(:expectedUpdatedAt AS timestamptz)
            """, nativeQuery = true)
    int advanceUpdatedAtAndTitleIfUnchanged(@Param("id") UUID id, @Param("userId") UUID userId,
            @Param("expectedUpdatedAt") Instant expectedUpdatedAt, @Param("title") String title);
}
