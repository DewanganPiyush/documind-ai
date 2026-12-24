package com.documind.rag;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Runtime configuration for RAG retrieval, prompt construction, citation validation, and chat retries
 * (docs/rag-implementation.md, §4).
 */
@Validated
@ConfigurationProperties(prefix = "documind.rag")
public record RagProperties(
        @Min(1) @Max(20) int topK,
        @DecimalMin("0.0") @DecimalMax("1.0") double similarityThreshold,
        @Min(500) @Max(100000) int maxContextChars,
        @Min(0) @Max(20) int maxHistoryMessages,
        boolean requireCitations,
        @Min(50) @Max(1000) int snippetMaxChars,
        @Min(0) @Max(3) int chatMaxRetries,
        @NotNull Duration chatRetryBackoff,
        @NotBlank String canaryToken) {

    @AssertTrue(message = "chatRetryBackoff must be strictly positive")
    public boolean isChatRetryBackoffPositive() {
        return chatRetryBackoff == null || (!chatRetryBackoff.isZero() && !chatRetryBackoff.isNegative());
    }

    @Override
    public String toString() {
        return "RagProperties[topK=%d, similarityThreshold=%s, maxContextChars=%d, maxHistoryMessages=%d, "
                .formatted(topK, similarityThreshold, maxContextChars, maxHistoryMessages)
                + "requireCitations=%s, snippetMaxChars=%d, chatMaxRetries=%d, chatRetryBackoff=%s, canaryToken=***]"
                .formatted(requireCitations, snippetMaxChars, chatMaxRetries, chatRetryBackoff);
    }
}
