package com.documind.chat;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Append-only message queries for {@link ChatMessage}. Callers must verify conversation ownership via
 * {@link ConversationRepository#findByIdAndUserId} before invoking message queries.
 *
 * <p>All queries break timestamp ties deterministically by {@code id}.
 */
public interface ChatMessageRepository extends JpaRepository<ChatMessage, UUID> {

    List<ChatMessage> findByConversationIdOrderByCreatedAtAscIdAsc(UUID conversationId);

    Page<ChatMessage> findByConversationIdOrderByCreatedAtAscIdAsc(UUID conversationId, Pageable pageable);

    /** Most recent 4 messages in reverse chronological order (reverse before passing to {@code PromptBuilder}). */
    List<ChatMessage> findTop4ByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId);

    List<ChatMessage> findByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId, Pageable pageable);

    Optional<ChatMessage> findFirstByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId);
}
