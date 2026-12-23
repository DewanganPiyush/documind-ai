package com.documind.rag;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Reads the model digest from Ollama's {@code GET /api/tags}. Other providers expose no revision.
 *
 * <p>For Ollama the digest is required: if the lookup fails transiently the caller retries, and if the model is
 * not pulled at all startup fails. Falling back to {@code null} would create a different embedding profile and
 * wrongly flag every document for reindexing.
 */
public class OllamaModelRevisionResolver implements ModelRevisionResolver {

    private final RestClient restClient;

    public OllamaModelRevisionResolver(String baseUrl, Duration timeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    @Override
    public Optional<String> resolve(String provider, String model) {
        if (!"ollama".equals(provider)) {
            return Optional.empty();
        }
        TagsResponse tags = restClient.get().uri("/api/tags").retrieve().body(TagsResponse.class);
        List<ModelTag> models = tags == null || tags.models() == null ? List.of() : tags.models();
        return models.stream()
                .filter(tag -> matches(tag.name(), model) || matches(tag.model(), model))
                .map(ModelTag::digest)
                .filter(digest -> digest != null && !digest.isBlank())
                .map(digest -> digest.contains(":") ? digest : "sha256:" + digest)
                .findFirst()
                .or(() -> {
                    throw new EmbeddingConfigurationException(
                            "Ollama embedding model '%s' is not available. Pull it first (ollama pull %s)."
                                    .formatted(model, model));
                });
    }

    /** {@code nomic-embed-text} matches {@code nomic-embed-text:latest}. */
    static boolean matches(String tagName, String configured) {
        if (tagName == null || configured == null) {
            return false;
        }
        if (tagName.equals(configured)) {
            return true;
        }
        return !configured.contains(":") && tagName.equals(configured + ":latest");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TagsResponse(List<ModelTag> models) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelTag(String name, String model, String digest) {
    }
}
