package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class EmbeddingRetryPolicyTest {

    @Test
    void constructorValidatesArguments() {
        EmbeddingCompatibilityValidator.Sleeper noop = d -> {
        };

        assertThatThrownBy(() -> new EmbeddingRetryPolicy(-1, Duration.ofSeconds(1), 2.0, Duration.ofSeconds(5), noop))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofMillis(-1), 2.0, Duration.ofSeconds(5), noop))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofSeconds(1), 2.0, Duration.ofMillis(-1), noop))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofSeconds(1), 0.5, Duration.ofSeconds(5), noop))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofSeconds(1), Double.NaN, Duration.ofSeconds(5), noop))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofSeconds(1), Double.POSITIVE_INFINITY, Duration.ofSeconds(5), noop))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, null, 2.0, Duration.ofSeconds(5), noop))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofSeconds(1), 2.0, null, noop))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EmbeddingRetryPolicy(1, Duration.ofSeconds(1), 2.0, Duration.ofSeconds(5), null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void identifiesSdkManagedRetryProviders() {
        EmbeddingRetryPolicy policy = new EmbeddingRetryPolicy(2, Duration.ofMillis(10), 2.0, Duration.ofMillis(50), d -> {
        });

        assertThat(policy.isProviderSdkManagedRetry("openai")).isTrue();
        assertThat(policy.isProviderSdkManagedRetry(" OpenAI ")).isTrue();
        assertThat(policy.isProviderSdkManagedRetry("google-genai")).isTrue();
        assertThat(policy.isProviderSdkManagedRetry("ollama")).isFalse();
        assertThat(policy.isProviderSdkManagedRetry("")).isFalse();
        assertThat(policy.isProviderSdkManagedRetry(null)).isFalse();
    }

    @Test
    void classifiesRetryableAndNonRetryableCausesSafely() {
        EmbeddingRetryPolicy policy = new EmbeddingRetryPolicy(2, Duration.ofMillis(10), 2.0, Duration.ofMillis(50), d -> {
        });

        assertThat(policy.shouldRetryInService("ollama", null)).isFalse();
        assertThat(policy.shouldRetryInService("openai", new TransientAiException("429"))).isFalse();
        assertThat(policy.shouldRetryInService("google-genai", new ResourceAccessException("io"))).isFalse();

        assertThat(policy.shouldRetryInService("ollama", new TransientAiException("temporary"))).isTrue();
        assertThat(policy.shouldRetryInService("ollama", new ResourceAccessException("timeout"))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                HttpClientErrorException.create(HttpStatus.REQUEST_TIMEOUT, "timeout", null, null, null))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "rate", null, null, null))).isTrue();
        assertThat(policy.shouldRetryInService("ollama",
                HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "down", null, null, null))).isTrue();

        assertThat(policy.shouldRetryInService("ollama", new AssertionError("fatal"))).isFalse();
        assertThat(policy.shouldRetryInService("ollama", new EmbeddingDimensionMismatchException("dim"))).isFalse();
        assertThat(policy.shouldRetryInService("ollama", new NonTransientAiException("bad"))).isFalse();
        assertThat(policy.shouldRetryInService("ollama", new IllegalArgumentException("arg"))).isFalse();
        assertThat(policy.shouldRetryInService("ollama",
                HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "400", null, null, null))).isFalse();

        // Retryable outer wrapping non-retryable inner must NOT retry.
        RuntimeException mixed = new TransientAiException("wrap", new NonTransientAiException("permanent"));
        assertThat(policy.shouldRetryInService("ollama", mixed)).isFalse();

        // Cyclic cause chain must terminate cleanly.
        RuntimeException outer = new RuntimeException("outer");
        RuntimeException inner = new TransientAiException("inner", outer);
        outer.initCause(inner);
        assertThat(policy.shouldRetryInService("ollama", outer)).isTrue();
    }

    @Test
    void executeRetriesWithClampedBackoffAndStopsWhenExhaustedOrNonRetryable() {
        List<Duration> sleeps = new ArrayList<>();
        EmbeddingRetryPolicy policy = new EmbeddingRetryPolicy(
                3, Duration.ofSeconds(2), 3.0, Duration.ofSeconds(5), sleeps::add);

        AtomicInteger attempts = new AtomicInteger();
        String result = policy.execute("ollama", () -> {
            if (attempts.incrementAndGet() < 4) {
                throw new ResourceAccessException("transient");
            }
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(attempts.get()).isEqualTo(4);
        assertThat(sleeps).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofSeconds(5));

        sleeps.clear();
        AtomicInteger failCount = new AtomicInteger();
        assertThatThrownBy(() -> policy.execute("ollama", () -> {
            failCount.incrementAndGet();
            throw new TransientAiException("still down");
        })).isInstanceOf(TransientAiException.class);
        assertThat(failCount.get()).isEqualTo(4);
        assertThat(sleeps).hasSize(3);

        sleeps.clear();
        AtomicInteger sdkAttempts = new AtomicInteger();
        assertThatThrownBy(() -> policy.execute("openai", () -> {
            sdkAttempts.incrementAndGet();
            throw new TransientAiException("sdk handles");
        })).isInstanceOf(TransientAiException.class);
        assertThat(sdkAttempts.get()).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void classifiesGoogleGenAiExceptionNamesAndStatusCodesWithoutSdkDependency() {
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_SERVER_EXCEPTION, null)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_IO_EXCEPTION, null)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_API_EXCEPTION, 408)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_CLIENT_EXCEPTION, 429)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_API_EXCEPTION, 503)).isTrue();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_CLIENT_EXCEPTION, 400)).isFalse();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(
                EmbeddingRetryPolicy.GOOGLE_GENAI_API_EXCEPTION, null)).isFalse();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError("java.lang.RuntimeException", 500)).isFalse();

        // Throwable cause-chain overload terminates cleanly on non-Google and cyclic exceptions.
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(a)).isFalse();
        assertThat(EmbeddingRetryPolicy.isGoogleGenAiTransientError(null)).isFalse();
    }
}
