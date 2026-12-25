package com.documind.rag;

import java.util.List;
import java.util.Objects;

/**
 * Detailed execution trace returned by {@link RagService#executeWithTrace} for evaluation and diagnostics.
 * Keeps the normal {@link RagAnswer} contract minimal while exposing retrieval snapshots and per-stage latency.
 */
public record RagExecutionTrace(
        RagAnswer answer,
        List<RetrievedChunk> retrievedChunks,
        List<RetrievedChunk> qualifyingChunks,
        boolean canaryLeaked,
        long embedLatencyMs,
        long searchLatencyMs,
        long llmLatencyMs,
        long totalLatencyMs) {

    public RagExecutionTrace {
        Objects.requireNonNull(answer, "answer must not be null");
        Objects.requireNonNull(retrievedChunks, "retrievedChunks must not be null");
        Objects.requireNonNull(qualifyingChunks, "qualifyingChunks must not be null");
        retrievedChunks = List.copyOf(retrievedChunks);
        qualifyingChunks = List.copyOf(qualifyingChunks);
        if (embedLatencyMs < 0 || searchLatencyMs < 0 || llmLatencyMs < 0 || totalLatencyMs < 0) {
            throw new IllegalArgumentException("latency values must be >= 0");
        }
    }
}
