package com.documind.rag;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration for the custom AI Actuator {@link AiHealthIndicator}.
 *
 * @param ollamaProbeEnabled whether health checks may issue a lightweight {@code GET /api/tags} request to Ollama
 *                           (never triggers calls to paid cloud providers)
 * @param ollamaProbeTimeout timeout applied to the optional Ollama health probe (1ms–10s)
 */
@Validated
@ConfigurationProperties(prefix = "documind.ai.health")
public record AiHealthProperties(
        boolean ollamaProbeEnabled,
        @NotNull Duration ollamaProbeTimeout) {

    public static final Duration DEFAULT_PROBE_TIMEOUT = Duration.ofSeconds(2);
    public static final Duration MAX_PROBE_TIMEOUT = Duration.ofSeconds(10);

    public AiHealthProperties {
        if (ollamaProbeTimeout == null) {
            ollamaProbeTimeout = DEFAULT_PROBE_TIMEOUT;
        }
    }

    @AssertTrue(message = "ollamaProbeTimeout must be strictly positive and at most 10s")
    public boolean isOllamaProbeTimeoutInRange() {
        return ollamaProbeTimeout == null
                || (!ollamaProbeTimeout.isZero()
                        && !ollamaProbeTimeout.isNegative()
                        && ollamaProbeTimeout.compareTo(MAX_PROBE_TIMEOUT) <= 0);
    }
}
