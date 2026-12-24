package com.documind.rag;

import java.util.Objects;
import java.util.UUID;

/**
 * A document chunk returned by pgvector cosine similarity search, preserving its original 1-based PDF page span.
 */
public record RetrievedChunk(
        long chunkId,
        UUID documentId,
        String documentName,
        String content,
        int pageStart,
        int pageEnd,
        double similarity) {

    public RetrievedChunk {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(documentName, "documentName must not be null");
        Objects.requireNonNull(content, "content must not be null");
        if (pageStart < 1) {
            throw new IllegalArgumentException("pageStart must be >= 1");
        }
        if (pageEnd < pageStart) {
            throw new IllegalArgumentException("pageEnd must be >= pageStart");
        }
    }
}
