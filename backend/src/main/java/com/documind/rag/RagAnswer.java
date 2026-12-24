package com.documind.rag;

import java.util.List;
import java.util.Objects;

/**
 * Result of executing the grounded RAG question-answering pipeline via {@link RagService}.
 */
public record RagAnswer(
        String content,
        boolean answerFound,
        List<CitationSource> sources,
        boolean llmCalled,
        int retrievedChunkCount,
        int qualifyingChunkCount,
        int invalidCitationCount) {

    public RagAnswer {
        Objects.requireNonNull(content, "content must not be null");
        Objects.requireNonNull(sources, "sources must not be null");
        sources = List.copyOf(sources);
        if (retrievedChunkCount < 0 || qualifyingChunkCount < 0 || invalidCitationCount < 0) {
            throw new IllegalArgumentException("chunk and citation counts must be >= 0");
        }
    }
}
