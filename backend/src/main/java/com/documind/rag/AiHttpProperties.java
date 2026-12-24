package com.documind.rag;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Shared HTTP timeout settings applied to outbound AI provider clients.
 *
 * @param connectTimeout TCP/TLS connect timeout (must fit in OkHttp/Netty millisecond {@code int})
 * @param readTimeout    per-read / socket idle timeout
 * @param overallTimeout wall-clock deadline covering connect, headers, and full response body read
 */
@Validated
@ConfigurationProperties(prefix = "documind.ai.http")
public record AiHttpProperties(
        @NotNull Duration connectTimeout,
        @NotNull Duration readTimeout,
        @NotNull Duration overallTimeout) {

    @AssertTrue(message = "All AI HTTP timeouts must be strictly positive")
    public boolean areTimeoutsPositive() {
        return isPositiveOrNull(connectTimeout)
                && isPositiveOrNull(readTimeout)
                && isPositiveOrNull(overallTimeout);
    }

    @AssertTrue(message = "connectTimeout must not exceed Integer.MAX_VALUE milliseconds")
    public boolean isConnectTimeoutInRange() {
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            return true;
        }
        try {
            return connectTimeout.toMillis() <= Integer.MAX_VALUE;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean isPositiveOrNull(Duration duration) {
        return duration == null || (!duration.isZero() && !duration.isNegative());
    }
}
