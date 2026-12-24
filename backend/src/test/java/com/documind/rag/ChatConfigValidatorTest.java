package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ChatConfigValidatorTest {

    private static final RagProperties DEFAULT_RAG = new RagProperties(
            5, 0.55, 8000, 4, true, 300, 1, Duration.ofSeconds(1), "CANARY");
    private static final AiHttpProperties DEFAULT_HTTP = new AiHttpProperties(
            Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(60));

    @Test
    void acceptsOllamaOpenAiAndGroqChatProviders() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.ai.openai.chat.timeout", "60s")
                .withProperty("spring.ai.openai.chat.max-retries", "1");

        assertThatCode(() -> validator("ollama", env).validate()).doesNotThrowAnyException();
        assertThatCode(() -> validator("openai", env).validate()).doesNotThrowAnyException();
        assertThatCode(() -> validator("groq", env).validate()).doesNotThrowAnyException();
    }

    @Test
    void rejectsGoogleGenAiChatUntilBoundedTimeoutIsSupported() {
        assertThatThrownBy(() -> validator("google-genai", new MockEnvironment()).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("google-genai")
                .hasMessageContaining("callTimeout");
    }

    @Test
    void rejectsUnknownProviderInvalidTimeoutAndNegativeRetries() {
        assertThatThrownBy(() -> validator("unknown", new MockEnvironment()).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported AI_CHAT_PROVIDER");

        MockEnvironment zeroTimeout = new MockEnvironment()
                .withProperty("spring.ai.openai.chat.timeout", "0s");
        assertThatThrownBy(() -> validator("openai", zeroTimeout).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spring.ai.openai.chat.timeout");

        MockEnvironment negativeRetries = new MockEnvironment()
                .withProperty("spring.ai.openai.chat.timeout", "60s")
                .withProperty("spring.ai.openai.chat.max-retries", "-1");
        assertThatThrownBy(() -> validator("groq", negativeRetries).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spring.ai.openai.chat.max-retries");
    }

    private static ChatConfigValidator validator(String chatProvider, MockEnvironment env) {
        return new ChatConfigValidator(
                new AiProperties(chatProvider, "ollama"), DEFAULT_RAG, DEFAULT_HTTP, env);
    }
}
