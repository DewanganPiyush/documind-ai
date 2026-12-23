package com.documind.rag;

import java.time.Duration;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * Startup validation of the embedding setup (docs/rag-implementation.md, §4.6, layers L1 and L2) followed by
 * resolution of the active embedding profile (§4.6.1). Any failure aborts startup: incompatible vectors would
 * silently corrupt search results, while a failed start is obvious.
 */
public class EmbeddingCompatibilityValidator {

    static final String PROBE_TEXT = "DocuMind embedding compatibility probe";

    private static final Logger log = LoggerFactory.getLogger(EmbeddingCompatibilityValidator.class);

    private final EmbeddingModel embeddingModel;
    private final EmbeddingProfileRepository repository;
    private final ModelRevisionResolver revisionResolver;
    private final AiProperties aiProperties;
    private final EmbeddingProperties properties;
    private final Sleeper sleeper;

    public EmbeddingCompatibilityValidator(EmbeddingModel embeddingModel, EmbeddingProfileRepository repository,
            ModelRevisionResolver revisionResolver, AiProperties aiProperties, EmbeddingProperties properties,
            Sleeper sleeper) {
        this.embeddingModel = embeddingModel;
        this.repository = repository;
        this.revisionResolver = revisionResolver;
        this.aiProperties = aiProperties;
        this.properties = properties;
        this.sleeper = sleeper;
    }

    public ActiveEmbeddingProfile validateAndResolve() {
        String provider = aiProperties.embeddingProvider();
        String model = properties.model();

        checkSchemaMatchesConfiguration();                                                  // L1
        String revision = withRetries("Model revision lookup",
                () -> revisionResolver.resolve(provider, model).orElse(null));
        float[] probe = withRetries("Embedding probe", () -> embeddingModel.embed(PROBE_TEXT));
        checkProbeVector(probe);                                                            // L2

        EmbeddingProfile candidate = new EmbeddingProfile(null, provider, model, revision,
                properties.dimensions(), blankToNull(properties.documentPrefix()),
                EmbeddingProfile.DOCUMENT_PREPROCESSING_VERSION, blankToNull(properties.queryPrefix()),
                EmbeddingProfile.QUERY_PREPROCESSING_VERSION);
        EmbeddingProfile active = repository.findOrCreate(candidate);

        log.info("Embedding setup validated. Active embedding profile #{}: {}", active.id(), active.label());
        long needingReindex = repository.countDocumentsNeedingReindex(active.id());
        if (needingReindex > 0) {
            log.warn("{} document(s) were embedded with a different embedding profile and need re-indexing. "
                    + "They are excluded from search until reprocessed.", needingReindex);
        }
        return new ActiveEmbeddingProfile(active);
    }

    private void checkSchemaMatchesConfiguration() {
        String expected = "vector(" + properties.dimensions() + ")";
        String actual = repository.embeddingColumnType();
        if (!expected.equals(actual)) {
            throw new EmbeddingConfigurationException(
                    "Embedding dimension mismatch: document_chunks.embedding is '%s' but EMBEDDING_DIMENSIONS=%d. "
                            .formatted(actual, properties.dimensions())
                            + "Change the configuration or add a migration; existing vectors cannot be reused.");
        }
    }

    private void checkProbeVector(float[] vector) {
        if (vector == null || vector.length != properties.dimensions()) {
            throw new EmbeddingConfigurationException(
                    "Embedding model '%s' returned %d dimensions, but %d are configured."
                            .formatted(properties.model(), vector == null ? 0 : vector.length,
                                    properties.dimensions()));
        }
        boolean allZero = true;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new EmbeddingConfigurationException(
                        "Embedding model '%s' returned a non-finite value.".formatted(properties.model()));
            }
            allZero &= value == 0.0f;
        }
        if (allZero) {
            throw new EmbeddingConfigurationException(
                    "Embedding model '%s' returned an all-zero vector.".formatted(properties.model()));
        }
    }

    private <T> T withRetries(String step, Supplier<T> action) {
        int maxAttempts = properties.probe().maxAttempts();
        Duration backoff = properties.probe().initialBackoff();
        for (int attempt = 1; ; attempt++) {
            try {
                return action.get();
            } catch (EmbeddingConfigurationException e) {
                throw e;                                     // configuration problems are not transient
            } catch (RuntimeException e) {
                if (attempt >= maxAttempts) {
                    throw new EmbeddingConfigurationException(
                            "%s against embedding provider '%s' failed after %d attempt(s): %s"
                                    .formatted(step, aiProperties.embeddingProvider(), attempt, e.getMessage()), e);
                }
                log.warn("{} failed (attempt {}/{}), retrying in {}: {}",
                        step, attempt, maxAttempts, backoff, e.getMessage());
                sleeper.sleep(backoff);
                backoff = backoff.multipliedBy(2);
            }
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** Abstraction over {@link Thread#sleep} so tests do not wait. */
    @FunctionalInterface
    public interface Sleeper {

        void sleep(Duration duration);

        static Sleeper threadSleeper() {
            return duration -> {
                try {
                    Thread.sleep(duration);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new EmbeddingConfigurationException("Interrupted while waiting to retry", e);
                }
            };
        }
    }
}
