package com.documind.rag;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Selected AI providers. Chat and embeddings are chosen independently
 * (see docs/architecture.md, "AI Provider Capabilities and Configuration").
 *
 * @param chatProvider      ollama | openai | groq | google-genai
 * @param embeddingProvider ollama | openai | google-genai
 */
@Validated
@ConfigurationProperties(prefix = "documind.ai")
public record AiProperties(@NotBlank String chatProvider, @NotBlank String embeddingProvider) {
}
