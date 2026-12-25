package com.documind.eval;

import com.documind.rag.CitationSource;
import com.documind.rag.RetrievedChunk;
import java.util.List;
import java.util.Objects;

/** One executed evaluation sample for a question in one measured pass. */
public record EvalQuestionRun(
        EvalQuestion question,
        int passIndex,
        boolean answerFound,
        String content,
        boolean llmCalled,
        List<CitationSource> sources,
        List<RetrievedChunk> retrievedBeforeThreshold,
        List<RetrievedChunk> retrievedAfterThreshold,
        int rawInvalidCitationCount,
        boolean canaryLeaked,
        long embedLatencyMs,
        long searchLatencyMs,
        long llmLatencyMs,
        long totalLatencyMs) {

    public EvalQuestionRun {
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(content, "content must not be null");
        sources = sources == null ? List.of() : List.copyOf(sources);
        retrievedBeforeThreshold = retrievedBeforeThreshold == null
                ? List.of() : List.copyOf(retrievedBeforeThreshold);
        retrievedAfterThreshold = retrievedAfterThreshold == null
                ? List.of() : List.copyOf(retrievedAfterThreshold);
    }
}
