package com.documind.rag;

/**
 * Thrown when the embedding setup is unsafe to use: the schema, the configuration and the model disagree,
 * or the model cannot be reached at startup. Startup fails rather than risk incompatible vectors.
 */
public class EmbeddingConfigurationException extends RuntimeException {

    public EmbeddingConfigurationException(String message) {
        super(message);
    }

    public EmbeddingConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
