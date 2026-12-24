package com.documind.rag;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Provider-aware retry execution policy for embedding requests. Prevents double retries across Spring AI and
 * provider SDKs:
 * <ul>
 *   <li>{@code ollama}: no SDK retries — retried here (default: 2 retries = 3 total calls, 2s + 4s backoff).</li>
 *   <li>{@code openai}: {@code openai-java-core}'s {@code RetryingHttpClient} owns retries — single attempt here.</li>
 *   <li>{@code google-genai}: {@code google-genai}'s OkHttp {@code RetryInterceptor} owns retries — single attempt
 *       here.</li>
 * </ul>
 */
public class EmbeddingRetryPolicy {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingRetryPolicy.class);

    static final String GOOGLE_GENAI_SERVER_EXCEPTION = "com.google.genai.errors.ServerException";
    static final String GOOGLE_GENAI_IO_EXCEPTION = "com.google.genai.errors.GenAiIOException";
    static final String GOOGLE_GENAI_API_EXCEPTION = "com.google.genai.errors.ApiException";
    static final String GOOGLE_GENAI_CLIENT_EXCEPTION = "com.google.genai.errors.ClientException";

    private final int maxRetries;
    private final Duration initialBackoff;
    private final double multiplier;
    private final Duration maxBackoff;
    private final EmbeddingCompatibilityValidator.Sleeper sleeper;

    public EmbeddingRetryPolicy(int maxRetries, Duration initialBackoff, double multiplier, Duration maxBackoff,
            EmbeddingCompatibilityValidator.Sleeper sleeper) {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must be >= 0");
        }
        Objects.requireNonNull(initialBackoff, "initialBackoff must not be null");
        Objects.requireNonNull(maxBackoff, "maxBackoff must not be null");
        Objects.requireNonNull(sleeper, "sleeper must not be null");
        if (initialBackoff.isNegative() || maxBackoff.isNegative()) {
            throw new IllegalArgumentException("backoff durations must be non-negative");
        }
        if (multiplier < 1.0 || !Double.isFinite(multiplier)) {
            throw new IllegalArgumentException("multiplier must be a finite value >= 1.0");
        }
        this.maxRetries = maxRetries;
        this.initialBackoff = initialBackoff;
        this.multiplier = multiplier;
        this.maxBackoff = maxBackoff;
        this.sleeper = sleeper;
    }

    /** Returns {@code true} when the provider's SDK already performs HTTP-level retries. */
    public boolean isProviderSdkManagedRetry(String provider) {
        String normalized = normalizeProvider(provider);
        return "openai".equals(normalized) || "google-genai".equals(normalized);
    }

    /**
     * Determines whether an embedding failure should be retried by {@link EmbeddingService}. Always returns
     * {@code false} for providers whose SDK already retries HTTP requests.
     */
    public boolean shouldRetryInService(String provider, Throwable throwable) {
        if (throwable == null || isProviderSdkManagedRetry(provider)) {
            return false;
        }
        boolean transientFound = false;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = throwable; current != null && visited.add(current); current = current.getCause()) {
            if (current instanceof Error
                    || current instanceof EmbeddingDimensionMismatchException
                    || current instanceof NonTransientAiException
                    || current instanceof IllegalArgumentException) {
                return false;
            }
            if (current instanceof TransientAiException || current instanceof ResourceAccessException) {
                transientFound = true;
            } else if (current instanceof HttpStatusCodeException httpException) {
                int code = httpException.getStatusCode().value();
                if (isRetryableHttpStatus(code)) {
                    transientFound = true;
                } else {
                    return false;
                }
            }
        }
        return transientFound;
    }

    /** Runs {@code action} with bounded exponential-backoff retries when the provider does not retry internally. */
    public <T> T execute(String provider, Supplier<T> action) {
        Objects.requireNonNull(action, "action must not be null");
        Duration backoff = clampBackoff(initialBackoff);
        for (int attempt = 1; ; attempt++) {
            try {
                return action.get();
            } catch (RuntimeException ex) {
                if (attempt > maxRetries || !shouldRetryInService(provider, ex)) {
                    throw ex;
                }
                log.warn("Embedding request to provider '{}' failed (attempt {}/{}), retrying in {}: {}",
                        normalizeProvider(provider), attempt, maxRetries + 1, backoff, ex.getClass().getSimpleName());
                sleeper.sleep(backoff);
                backoff = nextBackoff(backoff);
            }
        }
    }

    /**
     * Classifies Google GenAI Java SDK exceptions without introducing a compile-time dependency on the optional
     * {@code -Pgemini} profile. Walks the cause chain safely against cycles.
     */
    public static boolean isGoogleGenAiTransientError(Throwable throwable) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = throwable; current != null && visited.add(current); current = current.getCause()) {
            String className = current.getClass().getName();
            if (GOOGLE_GENAI_SERVER_EXCEPTION.equals(className) || GOOGLE_GENAI_IO_EXCEPTION.equals(className)) {
                return true;
            }
            if (GOOGLE_GENAI_API_EXCEPTION.equals(className) || GOOGLE_GENAI_CLIENT_EXCEPTION.equals(className)) {
                Integer code = extractStatusCodeReflectively(current);
                if (isGoogleGenAiTransientError(className, code)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isGoogleGenAiTransientError(String className, Integer statusCode) {
        if (GOOGLE_GENAI_SERVER_EXCEPTION.equals(className) || GOOGLE_GENAI_IO_EXCEPTION.equals(className)) {
            return true;
        }
        if (GOOGLE_GENAI_API_EXCEPTION.equals(className) || GOOGLE_GENAI_CLIENT_EXCEPTION.equals(className)) {
            return statusCode != null && isRetryableHttpStatus(statusCode);
        }
        return false;
    }

    private static boolean isRetryableHttpStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }

    private static Integer extractStatusCodeReflectively(Throwable throwable) {
        try {
            Method codeMethod = throwable.getClass().getMethod("code");
            Object value = codeMethod.invoke(throwable);
            return value instanceof Integer code ? code : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private Duration nextBackoff(Duration current) {
        double scaledNanos = current.toNanos() * multiplier;
        if (!Double.isFinite(scaledNanos) || scaledNanos >= maxBackoff.toNanos()) {
            return maxBackoff;
        }
        return clampBackoff(Duration.ofNanos((long) scaledNanos));
    }

    private Duration clampBackoff(Duration candidate) {
        return candidate.compareTo(maxBackoff) > 0 ? maxBackoff : candidate;
    }

    private static String normalizeProvider(String provider) {
        return provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
    }
}
