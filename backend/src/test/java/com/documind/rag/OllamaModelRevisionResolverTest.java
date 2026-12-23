package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OllamaModelRevisionResolverTest {

    @Test
    void untaggedModelMatchesLatestTag() {
        assertThat(OllamaModelRevisionResolver.matches("nomic-embed-text:latest", "nomic-embed-text")).isTrue();
        assertThat(OllamaModelRevisionResolver.matches("nomic-embed-text", "nomic-embed-text")).isTrue();
    }

    @Test
    void explicitTagMustMatchExactly() {
        assertThat(OllamaModelRevisionResolver.matches("nomic-embed-text:v1.5", "nomic-embed-text:v1.5")).isTrue();
        assertThat(OllamaModelRevisionResolver.matches("nomic-embed-text:latest", "nomic-embed-text:v1.5"))
                .isFalse();
        assertThat(OllamaModelRevisionResolver.matches("other-model:latest", "nomic-embed-text")).isFalse();
    }

    @Test
    void otherProvidersExposeNoRevision() {
        OllamaModelRevisionResolver resolver =
                new OllamaModelRevisionResolver("http://localhost:1", java.time.Duration.ofMillis(100));

        assertThat(resolver.resolve("openai", "text-embedding-3-small")).isEmpty();
        assertThat(resolver.resolve("google-genai", "some-model")).isEmpty();
    }
}
