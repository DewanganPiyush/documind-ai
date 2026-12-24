package com.documind.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.stereotype.Service;

/**
 * Single runtime entry point for generating document and query embeddings (layer L3 compatibility validation,
 * docs/rag-implementation.md §4.6).
 *
 * <p>Applies the active {@link EmbeddingProfile}'s task prefixes in one place so document and query embedding
 * paths cannot drift apart, batches document calls (default 32), preserves exact chunk ordering using each
 * {@link Embedding}'s returned index, avoids double retries across SDKs via {@link EmbeddingRetryPolicy}, and
 * rejects wrong dimensions, cardinality mismatches, non-finite values, and all-zero vectors.
 */
@Service
public class EmbeddingService {

    private final EmbeddingModel embeddingModel;
    private final ActiveEmbeddingProfile activeProfile;
    private final EmbeddingProperties embeddingProperties;
    private final EmbeddingRetryPolicy retryPolicy;

    public EmbeddingService(EmbeddingModel embeddingModel, ActiveEmbeddingProfile activeProfile,
            EmbeddingProperties embeddingProperties, EmbeddingRetryPolicy retryPolicy) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel must not be null");
        this.activeProfile = Objects.requireNonNull(activeProfile, "activeProfile must not be null");
        this.embeddingProperties = Objects.requireNonNull(embeddingProperties, "embeddingProperties must not be null");
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy must not be null");
    }

    /**
     * Generates validated embeddings for document chunk texts in batches of {@code documind.embedding.batch-size}
     * (default 32), returning vectors in the exact same order as {@code texts}.
     */
    public List<float[]> embedDocuments(List<String> texts) {
        return embedDocuments(texts, null);
    }

    /**
     * Generates validated embeddings in batches and optionally invokes {@code onBatchComplete} after each batch
     * finishes (outside any catch block so caller exceptions such as {@code LeaseLostException} abort immediately).
     */
    public List<float[]> embedDocuments(List<String> texts, Runnable onBatchComplete) {
        Objects.requireNonNull(texts, "texts must not be null");
        if (texts.isEmpty()) {
            return List.of();
        }
        EmbeddingProfile profile = activeProfile.profile();
        String prefix = profile.documentPrefix() == null ? "" : profile.documentPrefix();
        List<String> prefixed = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("Document text at index " + i + " must not be null or blank");
            }
            prefixed.add(prefix + text);
        }

        int batchSize = embeddingProperties.batchSize();
        List<float[]> allVectors = new ArrayList<>(prefixed.size());
        for (int start = 0; start < prefixed.size(); start += batchSize) {
            int end = Math.min(start + batchSize, prefixed.size());
            List<String> batch = prefixed.subList(start, end);
            allVectors.addAll(embedBatch(batch, profile));
            if (onBatchComplete != null) {
                onBatchComplete.run();
            }
        }
        return List.copyOf(allVectors);
    }

    /** Generates a single validated query embedding using the active profile's query prefix. */
    public float[] embedQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Query text must not be null or blank");
        }
        EmbeddingProfile profile = activeProfile.profile();
        String prefix = profile.queryPrefix() == null ? "" : profile.queryPrefix();
        return embedBatch(List.of(prefix + query), profile).getFirst();
    }

    public ActiveEmbeddingProfile activeProfile() {
        return activeProfile;
    }

    private List<float[]> embedBatch(List<String> batch, EmbeddingProfile profile) {
        int expectedCount = batch.size();
        int expectedDimensions = profile.dimensions();
        EmbeddingResponse response = retryPolicy.execute(profile.provider(),
                () -> embeddingModel.call(new EmbeddingRequest(batch, null)));
        if (response == null || response.getResults() == null) {
            throw new EmbeddingDimensionMismatchException(
                    "Embedding provider returned null response for batch of " + expectedCount + " input(s).");
        }
        List<Embedding> results = response.getResults();
        if (results.size() != expectedCount) {
            throw new EmbeddingDimensionMismatchException(
                    "Embedding provider returned %d vector(s) for %d input(s)."
                            .formatted(results.size(), expectedCount));
        }

        float[][] ordered = new float[expectedCount][];
        for (Embedding embedding : results) {
            if (embedding == null) {
                throw new EmbeddingDimensionMismatchException("Embedding provider returned a null embedding entry.");
            }
            int index = embedding.getIndex();
            if (index < 0 || index >= expectedCount) {
                throw new EmbeddingDimensionMismatchException(
                        "Embedding provider returned out-of-range index %d for batch size %d."
                                .formatted(index, expectedCount));
            }
            if (ordered[index] != null) {
                throw new EmbeddingDimensionMismatchException(
                        "Embedding provider returned duplicate embedding index %d.".formatted(index));
            }
            float[] vector = embedding.getOutput();
            validateVector(vector, expectedDimensions);
            ordered[index] = vector;
        }
        return List.of(ordered);
    }

    /**
     * Validates vector dimensionality, finiteness, and non-zero content without modifying the vector.
     */
    public static void validateVector(float[] vector, int expectedDimensions) {
        if (expectedDimensions <= 0) {
            throw new IllegalArgumentException("expectedDimensions must be positive");
        }
        if (vector == null || vector.length != expectedDimensions) {
            int actual = vector == null ? 0 : vector.length;
            throw new EmbeddingDimensionMismatchException(
                    "Embedding vector has %d dimensions, but %d are expected."
                            .formatted(actual, expectedDimensions));
        }
        boolean allZero = true;
        for (int i = 0; i < vector.length; i++) {
            float value = vector[i];
            if (!Float.isFinite(value)) {
                throw new EmbeddingDimensionMismatchException(
                        "Embedding vector contains a non-finite value at index " + i + ".");
            }
            if (value != 0.0f) {
                allZero = false;
            }
        }
        if (allZero) {
            throw new EmbeddingDimensionMismatchException("Embedding vector must not be all zeros.");
        }
    }
}
