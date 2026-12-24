package com.documind.chat.dto;

import jakarta.validation.constraints.NotBlank;

/** Request payload for {@code POST /api/v1/conversations/{id}/messages}. */
public record AskQuestionRequest(
        @NotBlank(message = "question must not be blank")
        @TrimmedSize(min = 3, max = 1000, message = "question must be between 3 and 1000 characters")
        String question) {
}
