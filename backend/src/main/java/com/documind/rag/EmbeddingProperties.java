package com.documind.rag;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Embedding configuration that is part of the embedding profile identity (docs/rag-implementation.md, §4.6.1).
 *
 * @param model          provider model name, e.g. {@code nomic-embed-text}
 * @param dimensions     expected vector size; must match the {@code document_chunks.embedding} column
 * @param documentPrefix task prefix applied to document text before embedding (may be empty)
 * @param queryPrefix    task prefix applied to questions before embedding (may be empty)
 * @param batchSize      number of chunks sent per embedding request (default {@code 32})
 * @param probe          startup probe settings
 */
@Validated
@ConfigurationProperties(prefix = "documind.embedding")
public record EmbeddingProperties(
        @NotBlank String model,
        @Positive int dimensions,
        String documentPrefix,
        String queryPrefix,
        @Min(1) @Max(256) int batchSize,
        @Valid @NotNull Probe probe) {

    /**
     * @param maxAttempts    attempts for the model probe and revision lookup before startup fails
     * @param initialBackoff delay before the second attempt; doubles on each further attempt
     */
    public record Probe(@Min(1) @Max(10) int maxAttempts, @NotNull Duration initialBackoff) {
    }
}
