package com.documind.rag;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fail-fast runtime validator for chat provider timeout and retry guarantees.
 *
 * <p>Verified Spring AI 2.1.1 chat behaviors:
 * <ul>
 *   <li><b>ollama:</b> {@code (1 + chatMaxRetries) * overallTimeout + backoff}. Default:
 *       {@code 2 * 60s + 1s = 121s}.</li>
 *   <li><b>openai / groq:</b> {@code (1 + maxRetries) * timeout + maxRetries * 8s} ({@code RetryingHttpClient}
 *       clamps retry delays to 8s). Default: {@code 2 * 60s + 8s = 128s}.</li>
 *   <li><b>google-genai:</b> disabled until Spring AI / {@code google-genai} exposes bounded HTTP request timeout
 *       and OkHttp {@code callTimeout} on the auto-configured client (defaults are 0/infinite).</li>
 * </ul>
 */
@Component
public class ChatConfigValidator implements InitializingBean {

    static final Duration OPENAI_SDK_MAX_RETRY_DELAY = Duration.ofSeconds(8);
    static final Duration DEFAULT_OPENAI_CHAT_TIMEOUT = Duration.ofSeconds(60);
    static final int DEFAULT_OPENAI_CHAT_MAX_RETRIES = 1;
    static final Duration MAX_OLLAMA_BACKOFF = ChatConfiguration.MAX_CHAT_RETRY_BACKOFF;

    private static final Logger log = LoggerFactory.getLogger(ChatConfigValidator.class);

    private final AiProperties aiProperties;
    private final RagProperties ragProperties;
    private final AiHttpProperties aiHttpProperties;
    private final Environment environment;

    public ChatConfigValidator(AiProperties aiProperties, RagProperties ragProperties,
            AiHttpProperties aiHttpProperties, Environment environment) {
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties must not be null");
        this.aiHttpProperties = Objects.requireNonNull(aiHttpProperties, "aiHttpProperties must not be null");
        this.environment = Objects.requireNonNull(environment, "environment must not be null");
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    public void validate() {
        String provider = normalize(aiProperties.chatProvider());
        Duration maxDuration = switch (provider) {
            case "google-genai" -> throw new IllegalStateException(
                    "AI_CHAT_PROVIDER=google-genai is disabled because Spring AI 2.1.1 / google-genai 2.7.0 "
                            + "does not expose bounded HTTP request timeout or OkHttp callTimeout settings on the "
                            + "auto-configured chat client (defaults are 0/infinite). "
                            + "Use AI_CHAT_PROVIDER=ollama, openai, or groq.");
            case "ollama" -> calculateOllamaMaxChatDuration();
            case "openai", "groq" -> calculateOpenAiCompatibleMaxChatDuration();
            default -> throw new IllegalStateException(
                    "Unsupported AI_CHAT_PROVIDER='" + provider + "'. Supported providers: ollama, openai, groq.");
        };

        log.info("Validated chat timeout/retry configuration for provider '{}': worstCaseRequestDuration={}",
                provider, maxDuration);
    }

    Duration calculateOllamaMaxChatDuration() {
        Duration perAttempt = aiHttpProperties.overallTimeout();
        if (perAttempt == null || perAttempt.isZero() || perAttempt.isNegative()) {
            throw new IllegalStateException("documind.ai.http.overall-timeout must be strictly positive");
        }
        int maxRetries = ragProperties.chatMaxRetries();
        if (maxRetries < 0) {
            throw new IllegalStateException("documind.rag.chat-max-retries must be >= 0");
        }
        Duration initialBackoff = ragProperties.chatRetryBackoff();
        Duration maxBackoff = initialBackoff.compareTo(MAX_OLLAMA_BACKOFF) > 0
                ? initialBackoff
                : MAX_OLLAMA_BACKOFF;
        Duration totalBackoff = sumBackoff(maxRetries, initialBackoff, 2, maxBackoff);
        return perAttempt.multipliedBy(1L + maxRetries).plus(totalBackoff);
    }

    Duration calculateOpenAiCompatibleMaxChatDuration() {
        String rawTimeout = environment.getProperty("spring.ai.openai.chat.timeout");
        Duration timeout = (rawTimeout == null || rawTimeout.isBlank())
                ? DEFAULT_OPENAI_CHAT_TIMEOUT
                : DurationStyle.detectAndParse(rawTimeout.trim());
        Integer maxRetriesProp = environment.getProperty(
                "spring.ai.openai.chat.max-retries", Integer.class, DEFAULT_OPENAI_CHAT_MAX_RETRIES);
        int maxRetries = maxRetriesProp == null ? DEFAULT_OPENAI_CHAT_MAX_RETRIES : maxRetriesProp;

        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalStateException("spring.ai.openai.chat.timeout must be strictly positive");
        }
        if (maxRetries < 0) {
            throw new IllegalStateException("spring.ai.openai.chat.max-retries must be >= 0");
        }
        return timeout.multipliedBy(1L + maxRetries)
                .plus(OPENAI_SDK_MAX_RETRY_DELAY.multipliedBy(maxRetries));
    }

    private static Duration sumBackoff(int maxRetries, Duration initialBackoff, int multiplier, Duration maxBackoff) {
        Duration sum = Duration.ZERO;
        Duration current = initialBackoff.compareTo(maxBackoff) > 0 ? maxBackoff : initialBackoff;
        for (int i = 0; i < maxRetries; i++) {
            sum = sum.plus(current);
            Duration next = current.multipliedBy(multiplier);
            current = next.compareTo(maxBackoff) > 0 ? maxBackoff : next;
        }
        return sum;
    }

    private static String normalize(String provider) {
        return provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
    }
}
