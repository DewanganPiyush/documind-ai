package com.documind.chat.dto;

import com.documind.chat.Conversation;
import java.time.Instant;
import java.util.UUID;

/** Response DTO for conversation creation, listing, and detail endpoints. */
public record ConversationResponse(
        UUID id,
        String title,
        UUID documentId,
        String documentName,
        Instant createdAt,
        Instant updatedAt) {

    public static ConversationResponse from(Conversation conversation, String documentName) {
        return new ConversationResponse(
                conversation.getId(),
                conversation.getTitle(),
                conversation.getDocumentId(),
                documentName,
                conversation.getCreatedAt(),
                conversation.getUpdatedAt());
    }
}
