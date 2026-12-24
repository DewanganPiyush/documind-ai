package com.documind.rag;

import java.util.Objects;

/**
 * Lightweight immutable representation of one prior conversation turn passed into {@link PromptBuilder} and
 * {@link RagService}, intentionally decoupled from persistence entities.
 */
public record ChatTurn(Role role, String content) {

    public enum Role {
        USER,
        ASSISTANT
    }

    public ChatTurn {
        Objects.requireNonNull(role, "role must not be null");
        Objects.requireNonNull(content, "content must not be null");
    }
}
