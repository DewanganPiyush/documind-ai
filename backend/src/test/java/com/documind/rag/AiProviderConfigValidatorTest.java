package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.util.ClassUtils;

/** Test 22 (partial): provider selection rules from docs/architecture.md §2.6, without starting a context. */
class AiProviderConfigValidatorTest {

    private final AiProviderConfigValidator validator = new AiProviderConfigValidator();

    @Test
    void defaultOllamaForBothIsValid() {
        assertThat(validator.validate(ollamaChat(ollamaEmbedding(new MockEnvironment())))).isEmpty();
    }

    @Test
    void groqChatWithOpenAiEmbeddingsIsValid() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("documind.ai.chat-provider", "groq")
                .withProperty("documind.ai.embedding-provider", "openai")
                .withProperty("spring.ai.model.chat", "openai")
                .withProperty("spring.ai.openai.chat.api-key", "groq-key")
                .withProperty("spring.ai.openai.chat.options.model", "some-groq-model")
                .withProperty("spring.ai.model.embedding", "openai")
                .withProperty("spring.ai.openai.embedding.api-key", "openai-key")
                .withProperty("spring.ai.openai.embedding.options.model", "text-embedding-3-small")
                .withProperty("documind.embedding.model", "text-embedding-3-small");

        assertThat(validator.validate(env)).isEmpty();
    }

    @Test
    void groqIsRejectedForEmbeddingsWithAClearMessage() {
        MockEnvironment env = ollamaChat(new MockEnvironment())
                .withProperty("documind.ai.embedding-provider", "groq");

        assertThat(validator.validate(env))
                .singleElement().asString()
                .contains("Groq is configured as a chat-only provider");
    }

    @Test
    void unknownProvidersAreRejected() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("documind.ai.chat-provider", "acme")
                .withProperty("documind.ai.embedding-provider", "acme");

        List<String> errors = validator.validate(env);

        assertThat(errors).hasSize(2);
        assertThat(errors.get(0)).contains("AI_CHAT_PROVIDER='acme' is not supported");
        assertThat(errors.get(1)).contains("AI_EMBEDDING_PROVIDER='acme' is not supported");
    }

    @Test
    void missingKeyAndModelAreNamedWithoutLeakingValues() {
        MockEnvironment env = ollamaEmbedding(new MockEnvironment())
                .withProperty("documind.ai.chat-provider", "openai")
                .withProperty("spring.ai.model.chat", "openai")
                .withProperty("spring.ai.openai.chat.api-key", "")
                .withProperty("spring.ai.openai.chat.options.model", " ");

        assertThat(validator.validate(env))
                .anySatisfy(e -> assertThat(e).contains("OPENAI_API_KEY is required"))
                .anySatisfy(e -> assertThat(e).contains("OPENAI_CHAT_MODEL is required"));
    }

    @Test
    void missingProfileFileIsDetected() {
        MockEnvironment env = ollamaEmbedding(new MockEnvironment())
                .withProperty("documind.ai.chat-provider", "ollama")
                .withProperty("spring.ai.model.chat", "none")
                .withProperty("spring.ai.ollama.chat.options.model", "llama3.2:3b");

        assertThat(validator.validate(env))
                .singleElement().asString()
                .contains("application-chat-ollama");
    }

    @Test
    void googleGenAiWithoutTheGeminiBuildFailsWithRebuildInstructions() {
        assumeFalse(ClassUtils.isPresent(AiProviderConfigValidator.GOOGLE_CHAT_CLASS, null),
                "Only meaningful in the default build (without -Pgemini)");
        MockEnvironment env = new MockEnvironment()
                .withProperty("documind.ai.chat-provider", "google-genai")
                .withProperty("documind.ai.embedding-provider", "google-genai");

        assertThat(validator.validate(env))
                .hasSize(2)
                .allSatisfy(e -> assertThat(e).contains("-Pgemini"));
    }

    @Test
    void googleGenAiIsValidInTheGeminiBuild() {
        assumeTrue(ClassUtils.isPresent(AiProviderConfigValidator.GOOGLE_CHAT_CLASS, null),
                "Only meaningful in the -Pgemini build");
        MockEnvironment env = new MockEnvironment()
                .withProperty("documind.ai.chat-provider", "google-genai")
                .withProperty("documind.ai.embedding-provider", "google-genai")
                .withProperty("spring.ai.model.chat", "google-genai")
                .withProperty("spring.ai.google.genai.api-key", "key")
                .withProperty("spring.ai.google.genai.chat.options.model", "a-gemini-model")
                .withProperty("spring.ai.model.embedding", "none")
                .withProperty("spring.ai.model.embedding.text", "google-genai")
                .withProperty("spring.ai.google.genai.embedding.api-key", "key")
                .withProperty("spring.ai.google.genai.embedding.text.options.model", "a-gemini-embedding")
                .withProperty("documind.embedding.model", "a-gemini-embedding");

        assertThat(validator.validate(env)).isEmpty();
    }

    @Test
    void geminiEmbeddingsRequireTheGenericSelectorToStayOff() {
        assumeTrue(ClassUtils.isPresent(AiProviderConfigValidator.GOOGLE_EMBEDDING_CLASS, null),
                "Only meaningful in the -Pgemini build");
        MockEnvironment env = ollamaChat(new MockEnvironment())
                .withProperty("documind.ai.embedding-provider", "google-genai")
                .withProperty("spring.ai.model.embedding", "ollama")
                .withProperty("spring.ai.model.embedding.text", "google-genai")
                .withProperty("spring.ai.google.genai.embedding.api-key", "key")
                .withProperty("spring.ai.google.genai.embedding.text.options.model", "a-gemini-embedding")
                .withProperty("documind.embedding.model", "a-gemini-embedding");

        assertThat(validator.validate(env))
                .singleElement().asString()
                .contains("spring.ai.model.embedding=none");
    }

    @Test
    void postProcessorStopsStartupWithAllProblemsListed() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("documind.ai.chat-provider", "acme")
                .withProperty("documind.ai.embedding-provider", "groq");

        assertThatThrownBy(() -> validator.postProcessEnvironment(env, new SpringApplication()))
                .isInstanceOf(AiProviderConfigValidator.AiProviderConfigurationException.class)
                .hasMessageContaining("AI_CHAT_PROVIDER='acme'")
                .hasMessageContaining("chat-only provider");
    }

    private static MockEnvironment ollamaChat(MockEnvironment env) {
        return env.withProperty("documind.ai.chat-provider", "ollama")
                .withProperty("spring.ai.model.chat", "ollama")
                .withProperty("spring.ai.ollama.chat.options.model", "llama3.2:3b");
    }

    private static MockEnvironment ollamaEmbedding(MockEnvironment env) {
        return env.withProperty("documind.ai.embedding-provider", "ollama")
                .withProperty("spring.ai.model.embedding", "ollama")
                .withProperty("spring.ai.ollama.embedding.options.model", "nomic-embed-text")
                .withProperty("documind.embedding.model", "nomic-embed-text");
    }
}
