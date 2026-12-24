package com.documind.ingestion;

import com.documind.rag.AiHttpProperties;
import com.documind.rag.AiProperties;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryProperties;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fail-fast startup validator ensuring the configured processing lease duration safely exceeds the worst-case
 * gap between progress-based heartbeats for the selected embedding provider (docs/architecture.md, §3.3).
 *
 * <p>Verified provider bounds:
 * <ul>
 *   <li><b>ollama:</b> {@code (1 + maxRetries) * overallTimeout + sum(exponentialBackoff)}. Server-directed
 *       {@code Retry-After} is not honored. Default: {@code 3 * 60s + (2s + 4s) = 186s}.</li>
 *   <li><b>openai:</b> {@code (1 + maxRetries) * timeout + maxRetries * 8s}. {@code openai-java-core 4.101.0}'s
 *       {@code RetryingHttpClient} clamps all retry delays (including {@code Retry-After}) to {@code 8s}.
 *       Default: {@code 3 * 60s + 2 * 8s = 196s}.</li>
 *   <li><b>google-genai:</b> disabled for async document processing because Spring AI 2.1.1 /
 *       {@code google-genai 2.7.0} exposes no bounded HTTP request timeout or {@code callTimeout} on the
 *       auto-configured client.</li>
 * </ul>
 */
@Component
public class ProcessingConfigValidator implements InitializingBean {

    static final Duration OPENAI_SDK_MAX_RETRY_DELAY = Duration.ofSeconds(8);
    static final Duration DEFAULT_OPENAI_TIMEOUT = Duration.ofSeconds(60);
    static final int DEFAULT_OPENAI_MAX_RETRIES = 3;
    static final int DEFAULT_OLLAMA_MAX_RETRIES = 2;
    static final Duration DEFAULT_OLLAMA_INITIAL_BACKOFF = Duration.ofSeconds(2);
    static final int DEFAULT_OLLAMA_MULTIPLIER = 2;
    static final Duration DEFAULT_OLLAMA_MAX_BACKOFF = Duration.ofSeconds(10);
    static final long SAFETY_MARGIN_DIVISOR = 5; // 20%
    static final Duration MIN_SAFETY_MARGIN = Duration.ofMillis(200);

    private static final Logger log = LoggerFactory.getLogger(ProcessingConfigValidator.class);

    private final ProcessingProperties processingProperties;
    private final AiProperties aiProperties;
    private final AiHttpProperties aiHttpProperties;
    private final ObjectProvider<SpringAiRetryProperties> retryPropertiesProvider;
    private final Environment environment;

    public ProcessingConfigValidator(ProcessingProperties processingProperties, AiProperties aiProperties,
            AiHttpProperties aiHttpProperties, ObjectProvider<SpringAiRetryProperties> retryPropertiesProvider,
            Environment environment) {
        this.processingProperties = Objects.requireNonNull(processingProperties, "processingProperties required");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties required");
        this.aiHttpProperties = Objects.requireNonNull(aiHttpProperties, "aiHttpProperties required");
        this.retryPropertiesProvider = Objects.requireNonNull(retryPropertiesProvider, "retryProperties required");
        this.environment = Objects.requireNonNull(environment, "environment required");
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    public void validate() {
        String provider = normalize(aiProperties.embeddingProvider());
        Duration maxSingleBatch = switch (provider) {
            case "google-genai" -> throw new IllegalStateException(
                    "AI_EMBEDDING_PROVIDER=google-genai is disabled for asynchronous document processing because "
                            + "Spring AI 2.1.1 / google-genai 2.7.0 cannot enforce a bounded HTTP request timeout "
                            + "or OkHttp callTimeout on the auto-configured client (defaults are 0/infinite). "
                            + "Use AI_EMBEDDING_PROVIDER=ollama or AI_EMBEDDING_PROVIDER=openai.");
            case "ollama" -> calculateOllamaMaxBatchDuration();
            case "openai" -> calculateOpenAiMaxBatchDuration();
            default -> throw new IllegalStateException(
                    "Unsupported AI_EMBEDDING_PROVIDER='" + provider + "' for asynchronous document processing. "
                            + "Supported providers: ollama, openai.");
        };

        Duration heartbeatInterval = processingProperties.heartbeatMinInterval();
        Duration maxHeartbeatGap = heartbeatInterval.plus(maxSingleBatch);
        Duration proportionalMargin = maxHeartbeatGap.dividedBy(SAFETY_MARGIN_DIVISOR);
        Duration safetyMargin = proportionalMargin.compareTo(MIN_SAFETY_MARGIN) < 0
                ? MIN_SAFETY_MARGIN
                : proportionalMargin;
        Duration minimumLease = maxHeartbeatGap.plus(safetyMargin);
        Duration configuredLease = processingProperties.leaseDuration();

        if (configuredLease.compareTo(minimumLease) < 0) {
            throw new IllegalStateException(
                    ("PROCESSING_LEASE_DURATION (%s) is too short for embedding provider '%s'. "
                            + "Max single batch duration=%s, heartbeatMinInterval=%s, "
                            + "required minimum lease (including safety margin)=%s.")
                            .formatted(configuredLease, provider, maxSingleBatch, heartbeatInterval, minimumLease));
        }

        log.info("Validated processing lease configuration for provider '{}': lease={}, maxSingleBatch={}, "
                + "heartbeatMinInterval={}, minimumRequiredLease={}",
                provider, configuredLease, maxSingleBatch, heartbeatInterval, minimumLease);
    }

    Duration calculateOllamaMaxBatchDuration() {
        SpringAiRetryProperties retry = retryPropertiesProvider.getIfAvailable();
        int maxRetries = retry != null ? retry.getMaxAttempts() : DEFAULT_OLLAMA_MAX_RETRIES;
        Duration initialBackoff = retry != null ? retry.getBackoff().getInitialInterval()
                : DEFAULT_OLLAMA_INITIAL_BACKOFF;
        int multiplier = retry != null ? retry.getBackoff().getMultiplier() : DEFAULT_OLLAMA_MULTIPLIER;
        Duration maxBackoff = retry != null ? retry.getBackoff().getMaxInterval() : DEFAULT_OLLAMA_MAX_BACKOFF;

        if (maxRetries < 0) {
            throw new IllegalStateException("spring.ai.retry.max-attempts must be >= 0");
        }
        Duration callTimeout = aiHttpProperties.overallTimeout();
        Duration totalCallTime = callTimeout.multipliedBy(1L + maxRetries);
        Duration totalBackoff = sumExponentialBackoff(maxRetries, initialBackoff, multiplier, maxBackoff);
        return totalCallTime.plus(totalBackoff);
    }

    Duration calculateOpenAiMaxBatchDuration() {
        String rawTimeout = environment.getProperty("spring.ai.openai.embedding.timeout");
        Duration timeout = (rawTimeout == null || rawTimeout.isBlank())
                ? DEFAULT_OPENAI_TIMEOUT
                : DurationStyle.detectAndParse(rawTimeout.trim());
        Integer maxRetriesProp = environment.getProperty(
                "spring.ai.openai.embedding.max-retries", Integer.class, DEFAULT_OPENAI_MAX_RETRIES);
        int maxRetries = maxRetriesProp == null ? DEFAULT_OPENAI_MAX_RETRIES : maxRetriesProp;

        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalStateException("spring.ai.openai.embedding.timeout must be strictly positive");
        }
        if (maxRetries < 0) {
            throw new IllegalStateException("spring.ai.openai.embedding.max-retries must be >= 0");
        }
        Duration totalCallTime = timeout.multipliedBy(1L + maxRetries);
        Duration totalRetryDelay = OPENAI_SDK_MAX_RETRY_DELAY.multipliedBy(maxRetries);
        return totalCallTime.plus(totalRetryDelay);
    }

    static Duration sumExponentialBackoff(int maxRetries, Duration initialBackoff, int multiplier,
            Duration maxBackoff) {
        if (maxRetries <= 0 || initialBackoff.isZero() || initialBackoff.isNegative()) {
            return Duration.ZERO;
        }
        Duration sum = Duration.ZERO;
        Duration current = clamp(initialBackoff, maxBackoff);
        int effectiveMultiplier = Math.max(1, multiplier);
        for (int i = 0; i < maxRetries; i++) {
            sum = sum.plus(current);
            current = clamp(current.multipliedBy(effectiveMultiplier), maxBackoff);
        }
        return sum;
    }

    private static Duration clamp(Duration value, Duration max) {
        return value.compareTo(max) > 0 ? max : value;
    }

    private static String normalize(String provider) {
        return provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
    }
}
