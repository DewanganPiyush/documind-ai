package com.documind.ingestion;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Lease, heartbeat, retry and recovery settings for asynchronous document processing
 * (docs/architecture.md, §3.3 and §7).
 */
@Validated
@ConfigurationProperties(prefix = "documind.processing")
public record ProcessingProperties(
        @NotNull Duration leaseDuration,
        @NotNull Duration heartbeatMinInterval,
        @Min(1) @Max(10) int maxAttempts,
        @NotNull Duration maxDuration,
        @NotNull Duration recoveryInterval,
        @NotNull Duration staleUploadAge) {

    @AssertTrue(message = "All processing durations must be positive")
    public boolean areDurationsPositive() {
        return isPositiveOrNull(leaseDuration)
                && isPositiveOrNull(heartbeatMinInterval)
                && isPositiveOrNull(maxDuration)
                && isPositiveOrNull(recoveryInterval)
                && isPositiveOrNull(staleUploadAge);
    }

    @AssertTrue(message = "heartbeatMinInterval must be shorter than leaseDuration")
    public boolean isHeartbeatShorterThanLease() {
        if (heartbeatMinInterval == null || leaseDuration == null) {
            return true;
        }
        return heartbeatMinInterval.compareTo(leaseDuration) < 0;
    }

    @AssertTrue(message = "leaseDuration must be shorter than maxDuration")
    public boolean isLeaseShorterThanMaxDuration() {
        if (leaseDuration == null || maxDuration == null) {
            return true;
        }
        return leaseDuration.compareTo(maxDuration) < 0;
    }

    private static boolean isPositiveOrNull(Duration duration) {
        return duration == null || (!duration.isZero() && !duration.isNegative());
    }
}
