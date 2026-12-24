package com.documind.ingestion;

import java.util.Objects;

/**
 * Immutable text chunk ready for embedding and persistence into {@code document_chunks}.
 *
 * @param chunkIndex zero-based sequential chunk index within the document
 * @param content    cleaned, non-blank chunk text
 * @param pageStart  1-based page number of the first contributing PDF page
 * @param pageEnd    1-based page number of the last contributing PDF page ({@code >= pageStart})
 * @param charCount  exact character length of {@code content}
 */
public record TextChunk(int chunkIndex, String content, int pageStart, int pageEnd, int charCount) {

    public TextChunk {
        if (chunkIndex < 0) {
            throw new IllegalArgumentException("chunkIndex must be >= 0");
        }
        Objects.requireNonNull(content, "content must not be null");
        if (content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        if (pageStart < 1) {
            throw new IllegalArgumentException("pageStart must be >= 1");
        }
        if (pageEnd < pageStart) {
            throw new IllegalArgumentException("pageEnd must be >= pageStart");
        }
        if (charCount != content.length() || charCount <= 0) {
            throw new IllegalArgumentException("charCount must equal positive content length");
        }
    }
}
