package com.documind.rag;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of validating a raw LLM response against the exact ordered chunks supplied in the prompt.
 */
public record CitationValidationResult(
        String content,
        boolean answerFound,
        List<CitationSource> sources,
        int invalidCitationCount,
        AbstentionReason abstentionReason) {

    public enum AbstentionReason {
        INSUFFICIENT_CONTEXT_SENTINEL,
        UNCITED_ANSWER,
        EMPTY_RESPONSE
    }

    public CitationValidationResult {
        Objects.requireNonNull(content, "content must not be null");
        Objects.requireNonNull(sources, "sources must not be null");
        sources = List.copyOf(sources);
        if (invalidCitationCount < 0) {
            throw new IllegalArgumentException("invalidCitationCount must be >= 0");
        }
    }
}
