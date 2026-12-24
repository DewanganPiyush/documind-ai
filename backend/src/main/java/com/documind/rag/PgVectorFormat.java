package com.documind.rag;

/**
 * Formats float vectors into PostgreSQL pgvector text literals ({@code "[v0,v1,...]"}) for safe parameter binding
 * with {@code CAST(? AS vector)}.
 */
public final class PgVectorFormat {

    private PgVectorFormat() {
    }

    /**
     * Serializes {@code vector} as a pgvector literal after checking exact dimensionality and finiteness.
     *
     * @throws IllegalArgumentException            if {@code expectedDimensions <= 0}, {@code vector} is null or
     *                                             empty, or any element is {@code NaN}/infinite
     * @throws EmbeddingDimensionMismatchException if {@code vector.length != expectedDimensions}
     */
    public static String format(float[] vector, int expectedDimensions) {
        if (expectedDimensions <= 0) {
            throw new IllegalArgumentException("expectedDimensions must be positive");
        }
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Embedding vector must not be null or empty");
        }
        if (vector.length != expectedDimensions) {
            throw new EmbeddingDimensionMismatchException(
                    "Embedding vector has %d dimensions, but %d are expected."
                            .formatted(vector.length, expectedDimensions));
        }
        StringBuilder builder = new StringBuilder(vector.length * 10 + 2);
        builder.append('[');
        for (int i = 0; i < vector.length; i++) {
            float value = vector[i];
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("Embedding vector contains non-finite value at index " + i);
            }
            if (i > 0) {
                builder.append(',');
            }
            float normalized = value == 0.0f ? 0.0f : value;
            builder.append(Float.toString(normalized));
        }
        builder.append(']');
        return builder.toString();
    }

    /** Serializes a non-empty finite vector without enforcing a fixed dimension. */
    public static String format(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Embedding vector must not be null or empty");
        }
        return format(vector, vector.length);
    }
}
