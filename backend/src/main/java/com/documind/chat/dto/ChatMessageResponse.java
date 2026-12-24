package com.documind.chat.dto;

import com.documind.chat.ChatMessage;
import com.documind.chat.MessageRole;
import com.documind.rag.CitationSource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Public response representation of one {@link ChatMessage}. Never exposes internal provider details. */
public record ChatMessageResponse(
        UUID id,
        MessageRole role,
        String content,
        Boolean answerFound,
        List<CitationSource> sources,
        Instant createdAt) {

    public ChatMessageResponse {
        sources = sources == null ? null : List.copyOf(sources);
    }

    public static ChatMessageResponse from(ChatMessage message) {
        return new ChatMessageResponse(
                message.getId(),
                message.getRole(),
                message.getContent(),
                message.getAnswerFound(),
                message.getSources(),
                message.getCreatedAt());
    }
}
