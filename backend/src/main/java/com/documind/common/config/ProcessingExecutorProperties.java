package com.documind.common.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Bounded pool and queue settings for the asynchronous document-processing executor.
 */
@Validated
@ConfigurationProperties(prefix = "documind.processing.executor")
public record ProcessingExecutorProperties(
        @Min(1) @Max(32) int corePoolSize,
        @Min(1) @Max(64) int maxPoolSize,
        @Min(1) @Max(1000) int queueCapacity,
        @Min(1) @Max(120) int awaitTerminationSeconds) {

    @AssertTrue(message = "corePoolSize must be less than or equal to maxPoolSize")
    public boolean isPoolRangeValid() {
        return corePoolSize <= maxPoolSize;
    }
}
