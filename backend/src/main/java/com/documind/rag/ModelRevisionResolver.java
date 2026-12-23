package com.documind.rag;

import java.util.Optional;

/**
 * Looks up the revision (digest) of an embedding model, when the provider exposes one.
 */
public interface ModelRevisionResolver {

    /**
     * @return the revision, or empty when the provider exposes none (OpenAI, Google GenAI)
     * @throws EmbeddingConfigurationException if the provider should expose one but the model is not available
     * @throws RuntimeException                for transient failures (the caller retries)
     */
    Optional<String> resolve(String provider, String model);
}
