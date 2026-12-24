package com.documind.ingestion;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Character-based text chunking parameters (docs/architecture.md, §3.5 and §7).
 *
 * @param size    target maximum chunk length in characters (default 1000)
 * @param overlap overlap length carried into the next chunk (must be strictly smaller than {@code size})
 */
@Validated
@ConfigurationProperties(prefix = "documind.chunking")
public record ChunkingProperties(
        @Min(100) @Max(10000) int size,
        @Min(0) int overlap) {

    @AssertTrue(message = "Chunk overlap must be smaller than chunk size")
    public boolean isOverlapSmallerThanSize() {
        return overlap < size;
    }
}
