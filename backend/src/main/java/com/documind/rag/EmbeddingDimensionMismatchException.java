package com.documind.rag;

/**
 * Thrown when an embedding provider returns vectors that fail runtime compatibility validation (layer L3):
 * wrong vector length, output cardinality mismatch, non-finite values ({@code NaN}/infinity), or an all-zero
 * vector. Vectors are never silently truncated or padded.
 */
public class EmbeddingDimensionMismatchException extends RuntimeException {

    public EmbeddingDimensionMismatchException(String message) {
        super(message);
    }

    public EmbeddingDimensionMismatchException(String message, Throwable cause) {
        super(message, cause);
    }
}
