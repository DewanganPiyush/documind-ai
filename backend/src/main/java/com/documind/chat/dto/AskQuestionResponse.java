package com.documind.chat.dto;

/** Response payload for {@code POST /api/v1/conversations/{id}/messages}. */
public record AskQuestionResponse(
        ChatMessageResponse userMessage,
        ChatMessageResponse assistantMessage) {
}
