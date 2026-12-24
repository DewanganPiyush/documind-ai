package com.documind.chat.dto;

import com.documind.chat.Conversation;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** Request payload for {@code POST /api/v1/conversations}. Both fields are optional. */
public record CreateConversationRequest(
        @Size(max = Conversation.MAX_TITLE_LENGTH, message = "title must not exceed 200 characters")
        String title,
        UUID documentId) {
}
