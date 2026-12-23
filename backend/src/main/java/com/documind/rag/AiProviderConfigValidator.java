package com.documind.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.util.ClassUtils;

/**
 * Fail-fast validation of the AI provider selection, before any bean is created
 * (docs/architecture.md, "AI Provider Capabilities and Configuration").
 *
 * <p>It runs after the configuration files are loaded, so it can check that the provider-specific profile file
 * ({@code application-chat-<provider>.yml}, {@code application-embedding-<provider>.*}) was applied and that every
 * required setting is present. Error messages name the environment variable, never its value.
 */
public class AiProviderConfigValidator implements EnvironmentPostProcessor, Ordered {

    static final Set<String> CHAT_PROVIDERS = Set.of("ollama", "openai", "groq", "google-genai");
    static final Set<String> EMBEDDING_PROVIDERS = Set.of("ollama", "openai", "google-genai");

    static final String GOOGLE_CHAT_CLASS = "org.springframework.ai.google.genai.GoogleGenAiChatModel";
    static final String GOOGLE_EMBEDDING_CLASS =
            "org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingModel";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getProperty("documind.ai.validation.enabled", Boolean.class, true)) {
            return;
        }
        List<String> errors = validate(environment);
        if (!errors.isEmpty()) {
            throw new AiProviderConfigurationException(
                    "Invalid AI provider configuration:\n - " + String.join("\n - ", errors));
        }
    }

    List<String> validate(ConfigurableEnvironment env) {
        List<String> errors = new ArrayList<>();
        String chat = normalise(env.getProperty("documind.ai.chat-provider", "ollama"));
        String embedding = normalise(env.getProperty("documind.ai.embedding-provider", "ollama"));
        ClassLoader classLoader = getClass().getClassLoader();

        if (!CHAT_PROVIDERS.contains(chat)) {
            errors.add("AI_CHAT_PROVIDER='%s' is not supported. Use one of: ollama, openai, groq, google-genai."
                    .formatted(chat));
        } else {
            validateChat(env, chat, classLoader, errors);
        }

        if ("groq".equals(embedding)) {
            errors.add("Groq is configured as a chat-only provider in DocuMind; "
                    + "use ollama, openai or google-genai for embeddings (AI_EMBEDDING_PROVIDER).");
        } else if (!EMBEDDING_PROVIDERS.contains(embedding)) {
            errors.add("AI_EMBEDDING_PROVIDER='%s' is not supported. Use one of: ollama, openai, google-genai."
                    .formatted(embedding));
        } else {
            validateEmbedding(env, embedding, classLoader, errors);
        }
        return errors;
    }

    private void validateChat(ConfigurableEnvironment env, String chat, ClassLoader classLoader,
            List<String> errors) {
        switch (chat) {
            case "ollama" -> {
                expectSelection(env, "spring.ai.model.chat", "ollama", "chat-ollama", errors);
                require(env, "spring.ai.ollama.chat.options.model", "OLLAMA_CHAT_MODEL", errors);
            }
            case "openai" -> {
                expectSelection(env, "spring.ai.model.chat", "openai", "chat-openai", errors);
                require(env, "spring.ai.openai.chat.api-key", "OPENAI_API_KEY", errors);
                require(env, "spring.ai.openai.chat.options.model", "OPENAI_CHAT_MODEL", errors);
            }
            case "groq" -> {
                expectSelection(env, "spring.ai.model.chat", "openai", "chat-groq", errors);
                require(env, "spring.ai.openai.chat.api-key", "GROQ_API_KEY", errors);
                require(env, "spring.ai.openai.chat.options.model", "GROQ_CHAT_MODEL", errors);
            }
            case "google-genai" -> {
                if (!ClassUtils.isPresent(GOOGLE_CHAT_CLASS, classLoader)) {
                    errors.add("AI_CHAT_PROVIDER=google-genai needs the Google GenAI integration. "
                            + "Rebuild the backend with -Pgemini (Docker: MAVEN_PROFILES=gemini).");
                    return;
                }
                expectSelection(env, "spring.ai.model.chat", "google-genai", "chat-google-genai", errors);
                require(env, "spring.ai.google.genai.api-key", "GEMINI_API_KEY", errors);
                require(env, "spring.ai.google.genai.chat.options.model", "GEMINI_CHAT_MODEL", errors);
            }
            default -> throw new IllegalStateException("Unhandled chat provider " + chat);
        }
    }

    private void validateEmbedding(ConfigurableEnvironment env, String embedding, ClassLoader classLoader,
            List<String> errors) {
        switch (embedding) {
            case "ollama" -> {
                expectSelection(env, "spring.ai.model.embedding", "ollama", "embedding-ollama", errors);
                require(env, "spring.ai.ollama.embedding.options.model", "OLLAMA_EMBEDDING_MODEL", errors);
            }
            case "openai" -> {
                expectSelection(env, "spring.ai.model.embedding", "openai", "embedding-openai", errors);
                require(env, "spring.ai.openai.embedding.api-key", "OPENAI_API_KEY", errors);
                require(env, "spring.ai.openai.embedding.options.model", "OPENAI_EMBEDDING_MODEL", errors);
            }
            case "google-genai" -> {
                if (!ClassUtils.isPresent(GOOGLE_EMBEDDING_CLASS, classLoader)) {
                    errors.add("AI_EMBEDDING_PROVIDER=google-genai needs the Google GenAI integration. "
                            + "Rebuild the backend with -Pgemini (Docker: MAVEN_PROFILES=gemini).");
                    return;
                }
                // The Google GenAI embedding selector is a different key; the generic one must stay "none".
                expectSelection(env, "spring.ai.model.embedding.text", "google-genai", "embedding-google-genai",
                        errors);
                expectSelection(env, "spring.ai.model.embedding", "none", "embedding-google-genai", errors);
                require(env, "spring.ai.google.genai.embedding.api-key", "GEMINI_API_KEY", errors);
                require(env, "spring.ai.google.genai.embedding.text.options.model", "GEMINI_EMBEDDING_MODEL",
                        errors);
            }
            default -> throw new IllegalStateException("Unhandled embedding provider " + embedding);
        }
        require(env, "documind.embedding.model", "the embedding model variable", errors);
    }

    private static void expectSelection(ConfigurableEnvironment env, String key, String expected, String profile,
            List<String> errors) {
        String actual = env.getProperty(key);
        if (!expected.equals(actual)) {
            errors.add("Expected %s=%s but found '%s'. Is the profile file application-%s.* on the classpath?"
                    .formatted(key, expected, actual, profile));
        }
    }

    private static void require(ConfigurableEnvironment env, String key, String variable, List<String> errors) {
        String value = env.getProperty(key);
        if (value == null || value.isBlank()) {
            errors.add("%s is required for the selected provider (property %s).".formatted(variable, key));
        }
    }

    private static String normalise(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;                // after the config data files have been loaded
    }

    /** Signals an invalid provider selection; startup stops with the listed problems. */
    public static class AiProviderConfigurationException extends IllegalStateException {

        public AiProviderConfigurationException(String message) {
            super(message);
        }
    }
}
