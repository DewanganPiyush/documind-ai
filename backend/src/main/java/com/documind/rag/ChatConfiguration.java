package com.documind.rag;

import java.time.Duration;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.web.client.ResourceAccessException;

/**
 * Configures chat-model retry execution without changing embedding retry behavior.
 *
 * <p>{@code OllamaChatAutoConfiguration} injects the Spring {@link RetryTemplate} bean (whereas
 * {@code OllamaEmbeddingModel} ignores it). Defining a dedicated {@code retryTemplate} bean with
 * {@code maxRetries = 1} (2 total attempts, default 1s backoff) keeps synchronous chat latency bounded while
 * {@code EmbeddingRetryPolicy} and {@code ProcessingConfigValidator} continue reading
 * {@code spring.ai.retry.max-attempts: 2} (3 total attempts) for asynchronous ingestion.
 */
@Configuration(proxyBeanMethods = false)
public class ChatConfiguration {

    static final Duration MAX_CHAT_RETRY_BACKOFF = Duration.ofSeconds(5);

    @Bean
    RetryTemplate retryTemplate(RagProperties ragProperties) {
        Duration initialBackoff = ragProperties.chatRetryBackoff();
        Duration maxBackoff = initialBackoff.compareTo(MAX_CHAT_RETRY_BACKOFF) > 0
                ? initialBackoff
                : MAX_CHAT_RETRY_BACKOFF;
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(ragProperties.chatMaxRetries())
                .includes(TransientAiException.class)
                .includes(ResourceAccessException.class)
                .delay(initialBackoff)
                .multiplier(2.0)
                .maxDelay(maxBackoff)
                .build();
        return new RetryTemplate(policy);
    }
}
