package com.documind.rag;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of a validly cited document chunk returned to callers and persisted with assistant messages
 * (docs/api-documentation.md §6.3).
 *
 * <p>{@code index} preserves the original 1-based number assigned in the prompt (never renumbered), so {@code [3]}
 * in the answer text always maps to {@code index: 3}.
 */
public record CitationSource(
        int index,
        UUID documentId,
        String documentName,
        int pageStart,
        int pageEnd,
        double similarity,
        String snippet) {

    public CitationSource {
        if (index < 1) {
            throw new IllegalArgumentException("index must be >= 1");
        }
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(documentName, "documentName must not be null");
        Objects.requireNonNull(snippet, "snippet must not be null");
        if (pageStart < 1) {
            throw new IllegalArgumentException("pageStart must be >= 1");
        }
        if (pageEnd < pageStart) {
            throw new IllegalArgumentException("pageEnd must be >= pageStart");
        }
        if (!Double.isFinite(similarity)) {
            throw new IllegalArgumentException("similarity must be finite");
        }
    }
}
