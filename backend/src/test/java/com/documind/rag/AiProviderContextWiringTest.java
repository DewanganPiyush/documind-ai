package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.documind.ingestion.ProcessingConfigValidator;
import com.documind.ingestion.ProcessingProperties;
import com.openai.core.ClientOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaConnectionProperties;
import org.springframework.ai.model.ollama.autoconfigure.OllamaDecisionAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiDecisionAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryAutoConfiguration;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationImportSelector;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotationAttributes;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.ClassUtils;

/**
 * Test #22: full Spring {@link ApplicationContextRunner} wiring verification across supported and
 * optional AI provider combinations using the real Spring AI auto-configurations and profile files.
 *
 * <p>Uses dummy credentials only and performs zero external API calls.
 *
 * <ul>
 *   <li><b>Context Group A:</b> supported Ollama, OpenAI, and Groq combinations with
 *       {@link AiProviderConfigValidator} and {@link EmbeddingConfiguration#aiModelBeanVerifier}.</li>
 *   <li><b>Context Group B:</b> Google GenAI auto-configuration tests (strictly without
 *       {@link ChatConfigValidator} or {@link ProcessingConfigValidator}), guarded by
 *       {@code assumeTrue} so they run only under {@code -Pgemini}.</li>
 *   <li><b>Context Group C:</b> production startup validator rejection tests for
 *       {@code google-genai} (strictly without Google GenAI auto-configuration), executed in both
 *       the default and {@code -Pgemini} builds.</li>
 * </ul>
 */
class AiProviderContextWiringTest {

    private static final String GOOGLE_GENAI_AUTO_CONFIG_PREFIX =
            "org.springframework.ai.model.google.genai.autoconfigure.";

    private static final List<String> OPTIONAL_GOOGLE_AUTO_CONFIGS = List.of(
            GOOGLE_GENAI_AUTO_CONFIG_PREFIX + "chat.GoogleGenAiChatAutoConfiguration",
            GOOGLE_GENAI_AUTO_CONFIG_PREFIX + "embedding.GoogleGenAiEmbeddingConnectionAutoConfiguration",
            GOOGLE_GENAI_AUTO_CONFIG_PREFIX + "embedding.GoogleGenAiTextEmbeddingAutoConfiguration",
            GOOGLE_GENAI_AUTO_CONFIG_PREFIX + "decision.GoogleGenAiDecisionConnectionAutoConfiguration",
            GOOGLE_GENAI_AUTO_CONFIG_PREFIX + "decision.GoogleGenAiDecisionAutoConfiguration");

    private static final String DUMMY_OPENAI_KEY = "dummy-openai-key";
    private static final String DUMMY_GROQ_KEY = "dummy-groq-key";
    private static final String DUMMY_GEMINI_KEY = "dummy-gemini-key";
    private static final String DEFAULT_OLLAMA_URL = "http://localhost:11434";
    private static final String DEFAULT_OPENAI_URL = "https://api.openai.com";
    private static final String DEFAULT_GROQ_URL = "https://api.groq.com/openai";

    private static final List<String> ALL_AVAILABLE_AUTO_CONFIG_NAMES = loadAvailableAutoConfigurationNames();

    // -------------------------------------------------------------------------
    // Context Group A — Supported provider combinations
    // -------------------------------------------------------------------------

    @Test
    void ollamaChatAndOllamaEmbeddings() {
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=ollama",
                        "AI_EMBEDDING_PROVIDER=ollama",
                        "OLLAMA_BASE_URL=http://ollama.local:11434",
                        "OLLAMA_CHAT_MODEL=llama3.2:3b",
                        "OLLAMA_EMBEDDING_MODEL=nomic-embed-text")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertSingleChatModel(context, OllamaChatModel.class);
                    assertSingleEmbeddingModel(context, OllamaEmbeddingModel.class);
                    assertThat(context.containsBean("googleGenAiEmbeddingConnectionDetails")).isFalse();

                    OllamaConnectionProperties ollamaProps = context.getBean(OllamaConnectionProperties.class);
                    assertThat(ollamaProps.getBaseUrl()).isEqualTo("http://ollama.local:11434");
                });
    }

    @Test
    void openAiChatAndOpenAiEmbeddings() {
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=openai",
                        "AI_EMBEDDING_PROVIDER=openai",
                        "OPENAI_BASE_URL=https://openai.example.test",
                        "OPENAI_API_KEY=" + DUMMY_OPENAI_KEY,
                        "OPENAI_CHAT_MODEL=gpt-4o-mini",
                        "OPENAI_EMBEDDING_MODEL=text-embedding-3-small")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ChatModel chatModel = assertSingleChatModel(context, OpenAiChatModel.class);
                    EmbeddingModel embeddingModel = assertSingleEmbeddingModel(context, OpenAiEmbeddingModel.class);

                    OpenAiChatProperties chatProps = context.getBean(OpenAiChatProperties.class);
                    OpenAiEmbeddingProperties embeddingProps = context.getBean(OpenAiEmbeddingProperties.class);
                    assertThat(chatProps.getBaseUrl()).isEqualTo("https://openai.example.test");
                    assertThat(chatProps.getApiKey()).isEqualTo(DUMMY_OPENAI_KEY);
                    assertThat(embeddingProps.getBaseUrl()).isEqualTo("https://openai.example.test");
                    assertThat(embeddingProps.getApiKey()).isEqualTo(DUMMY_OPENAI_KEY);

                    ClientOptions chatOptions = openAiClientOptions(chatModel);
                    ClientOptions embeddingOptions = openAiClientOptions(embeddingModel);
                    assertThat(chatOptions.baseUrl()).startsWith("https://openai.example.test");
                    assertThat(chatOptions.apiKey()).contains(DUMMY_OPENAI_KEY);
                    assertThat(embeddingOptions.baseUrl()).startsWith("https://openai.example.test");
                    assertThat(embeddingOptions.apiKey()).contains(DUMMY_OPENAI_KEY);
                });
    }

    @Test
    void groqChatAndOpenAiEmbeddingsUseIsolatedBaseUrlsAndApiKeys() {
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=groq",
                        "AI_EMBEDDING_PROVIDER=openai",
                        "GROQ_API_KEY=" + DUMMY_GROQ_KEY,
                        "GROQ_CHAT_MODEL=llama-3.3-70b-versatile",
                        "OPENAI_BASE_URL=https://openai-embeddings.example.test",
                        "OPENAI_API_KEY=" + DUMMY_OPENAI_KEY,
                        "OPENAI_EMBEDDING_MODEL=text-embedding-3-small")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ChatModel chatModel = assertSingleChatModel(context, OpenAiChatModel.class);
                    EmbeddingModel embeddingModel = assertSingleEmbeddingModel(context, OpenAiEmbeddingModel.class);

                    OpenAiChatProperties chatProps = context.getBean(OpenAiChatProperties.class);
                    OpenAiEmbeddingProperties embeddingProps = context.getBean(OpenAiEmbeddingProperties.class);
                    assertThat(chatProps.getBaseUrl()).isEqualTo(DEFAULT_GROQ_URL);
                    assertThat(chatProps.getApiKey()).isEqualTo(DUMMY_GROQ_KEY);
                    assertThat(embeddingProps.getBaseUrl()).isEqualTo("https://openai-embeddings.example.test");
                    assertThat(embeddingProps.getApiKey()).isEqualTo(DUMMY_OPENAI_KEY);

                    // Inspect the actual wired OpenAIClient instances to prove zero credential/URL cross-talk.
                    ClientOptions chatOptions = openAiClientOptions(chatModel);
                    ClientOptions embeddingOptions = openAiClientOptions(embeddingModel);
                    assertThat(chatOptions.baseUrl()).startsWith(DEFAULT_GROQ_URL);
                    assertThat(chatOptions.apiKey()).contains(DUMMY_GROQ_KEY);
                    assertThat(embeddingOptions.baseUrl()).startsWith("https://openai-embeddings.example.test");
                    assertThat(embeddingOptions.apiKey()).contains(DUMMY_OPENAI_KEY);
                    assertThat(chatOptions.baseUrl()).isNotEqualTo(embeddingOptions.baseUrl());
                    assertThat(chatOptions.apiKey()).isNotEqualTo(embeddingOptions.apiKey());
                });
    }

    @Test
    void groqChatAndOllamaEmbeddings() {
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=groq",
                        "AI_EMBEDDING_PROVIDER=ollama",
                        "GROQ_API_KEY=" + DUMMY_GROQ_KEY,
                        "GROQ_CHAT_MODEL=llama-3.3-70b-versatile",
                        "OLLAMA_EMBEDDING_MODEL=nomic-embed-text")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ChatModel chatModel = assertSingleChatModel(context, OpenAiChatModel.class);
                    assertSingleEmbeddingModel(context, OllamaEmbeddingModel.class);

                    ClientOptions chatOptions = openAiClientOptions(chatModel);
                    assertThat(chatOptions.baseUrl()).startsWith(DEFAULT_GROQ_URL);
                    assertThat(chatOptions.apiKey()).contains(DUMMY_GROQ_KEY);
                    assertThat(context.getBean(OllamaConnectionProperties.class).getBaseUrl())
                            .isEqualTo(DEFAULT_OLLAMA_URL);
                });
    }

    @Test
    void openAiChatAndOllamaEmbeddings() {
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=openai",
                        "AI_EMBEDDING_PROVIDER=ollama",
                        "OPENAI_API_KEY=" + DUMMY_OPENAI_KEY,
                        "OPENAI_CHAT_MODEL=gpt-4o-mini",
                        "OLLAMA_EMBEDDING_MODEL=nomic-embed-text")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    ChatModel chatModel = assertSingleChatModel(context, OpenAiChatModel.class);
                    assertSingleEmbeddingModel(context, OllamaEmbeddingModel.class);

                    ClientOptions chatOptions = openAiClientOptions(chatModel);
                    assertThat(chatOptions.baseUrl()).startsWith(DEFAULT_OPENAI_URL);
                    assertThat(chatOptions.apiKey()).contains(DUMMY_OPENAI_KEY);
                    assertThat(context.getBean(OllamaConnectionProperties.class).getBaseUrl())
                            .isEqualTo(DEFAULT_OLLAMA_URL);
                });
    }

    // -------------------------------------------------------------------------
    // Context Group B — Google GenAI auto-configuration (-Pgemini only)
    // Strictly excludes ChatConfigValidator and ProcessingConfigValidator.
    // -------------------------------------------------------------------------

    @Test
    void googleGenAiChatAndEmbeddingsAutoConfigureUnderGeminiProfile() {
        assumeTrue(isGeminiOnClasspath(), "Only meaningful in the -Pgemini build");
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=google-genai",
                        "AI_EMBEDDING_PROVIDER=google-genai",
                        "GEMINI_API_KEY=" + DUMMY_GEMINI_KEY,
                        "GEMINI_CHAT_MODEL=gemini-2.5-flash",
                        "GEMINI_EMBEDDING_MODEL=text-embedding-004")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getProperty("spring.ai.model.embedding"))
                            .isEqualTo("none");
                    assertThat(context.getEnvironment().getProperty("spring.ai.model.embedding.text"))
                            .isEqualTo("google-genai");
                    assertThat(context.getEnvironment().getProperty("spring.ai.google.genai.api-key"))
                            .isEqualTo(DUMMY_GEMINI_KEY);
                    assertThat(context.getEnvironment().getProperty("spring.ai.google.genai.embedding.api-key"))
                            .isEqualTo(DUMMY_GEMINI_KEY);
                    assertThat(context.containsBean("googleGenAiEmbeddingConnectionDetails")).isTrue();
                    assertSingleChatModelByClassName(context, AiProviderConfigValidator.GOOGLE_CHAT_CLASS);
                    assertSingleEmbeddingModelByClassName(context, AiProviderConfigValidator.GOOGLE_EMBEDDING_CLASS);
                });
    }

    @Test
    void googleGenAiChatWithOllamaEmbeddingsAutoConfiguresUnderGeminiProfile() {
        assumeTrue(isGeminiOnClasspath(), "Only meaningful in the -Pgemini build");
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=google-genai",
                        "AI_EMBEDDING_PROVIDER=ollama",
                        "GEMINI_API_KEY=" + DUMMY_GEMINI_KEY,
                        "GEMINI_CHAT_MODEL=gemini-2.5-flash",
                        "OLLAMA_EMBEDDING_MODEL=nomic-embed-text")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.containsBean("googleGenAiEmbeddingConnectionDetails")).isFalse();
                    assertSingleChatModelByClassName(context, AiProviderConfigValidator.GOOGLE_CHAT_CLASS);
                    assertSingleEmbeddingModel(context, OllamaEmbeddingModel.class);
                    assertThat(context.getBean(OllamaConnectionProperties.class).getBaseUrl())
                            .isEqualTo(DEFAULT_OLLAMA_URL);
                });
    }

    @Test
    void ollamaChatWithGoogleGenAiEmbeddingsAutoConfiguresUnderGeminiProfile() {
        assumeTrue(isGeminiOnClasspath(), "Only meaningful in the -Pgemini build");
        wiringRunner()
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=ollama",
                        "AI_EMBEDDING_PROVIDER=google-genai",
                        "OLLAMA_CHAT_MODEL=llama3.2:3b",
                        "GEMINI_API_KEY=" + DUMMY_GEMINI_KEY,
                        "GEMINI_EMBEDDING_MODEL=text-embedding-004")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.containsBean("googleGenAiEmbeddingConnectionDetails")).isTrue();
                    assertSingleChatModel(context, OllamaChatModel.class);
                    assertSingleEmbeddingModelByClassName(context, AiProviderConfigValidator.GOOGLE_EMBEDDING_CLASS);
                    assertThat(context.getEnvironment().getProperty("spring.ai.model.embedding"))
                            .isEqualTo("none");
                    assertThat(context.getEnvironment().getProperty("spring.ai.model.embedding.text"))
                            .isEqualTo("google-genai");
                });
    }

    // -------------------------------------------------------------------------
    // Context Group C — Production validator rejection (default AND -Pgemini)
    // Strictly excludes Google GenAI auto-configuration.
    // -------------------------------------------------------------------------

    @Test
    void chatConfigValidatorRejectsGoogleGenAiChatAtStartup() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PropsConfig.class, ChatConfigValidator.class)
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=google-genai",
                        "AI_EMBEDDING_PROVIDER=ollama",
                        "GEMINI_API_KEY=" + DUMMY_GEMINI_KEY,
                        "GEMINI_CHAT_MODEL=gemini-2.5-flash")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("AI_CHAT_PROVIDER=google-genai is disabled")
                            .hasMessageContaining("callTimeout");
                });
    }

    @Test
    void processingConfigValidatorRejectsGoogleGenAiEmbeddingsAtStartup() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(SpringAiRetryAutoConfiguration.class))
                .withUserConfiguration(PropsConfig.class, ProcessingPropsConfig.class, ProcessingConfigValidator.class)
                .withPropertyValues(
                        "AI_CHAT_PROVIDER=ollama",
                        "AI_EMBEDDING_PROVIDER=google-genai",
                        "GEMINI_API_KEY=" + DUMMY_GEMINI_KEY,
                        "GEMINI_EMBEDDING_MODEL=text-embedding-004")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause()
                            .hasMessageContaining("AI_EMBEDDING_PROVIDER=google-genai is disabled")
                            .hasMessageContaining("callTimeout");
                });
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static ApplicationContextRunner wiringRunner() {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withInitializer(context -> new AiProviderConfigValidator()
                        .postProcessEnvironment(context.getEnvironment(), new SpringApplication()))
                .withUserConfiguration(
                        AiAutoConfigurationImportConfig.class,
                        PropsConfig.class,
                        AiHttpClientConfiguration.class,
                        ChatConfiguration.class,
                        ModelVerifierConfig.class);
    }

    private static List<String> loadAvailableAutoConfigurationNames() {
        List<String> names = new ArrayList<>(List.of(
                HttpClientAutoConfiguration.class.getName(),
                ImperativeHttpClientAutoConfiguration.class.getName(),
                RestClientAutoConfiguration.class.getName(),
                SpringAiRetryAutoConfiguration.class.getName(),
                ToolCallingAutoConfiguration.class.getName(),
                OllamaApiAutoConfiguration.class.getName(),
                OllamaChatAutoConfiguration.class.getName(),
                OllamaEmbeddingAutoConfiguration.class.getName(),
                OllamaDecisionAutoConfiguration.class.getName(),
                OpenAiChatAutoConfiguration.class.getName(),
                OpenAiResponsesChatAutoConfiguration.class.getName(),
                OpenAiEmbeddingAutoConfiguration.class.getName(),
                OpenAiDecisionAutoConfiguration.class.getName()));
        ClassLoader classLoader = AiProviderContextWiringTest.class.getClassLoader();
        for (String className : OPTIONAL_GOOGLE_AUTO_CONFIGS) {
            if (ClassUtils.isPresent(className, classLoader)) {
                names.add(className);
            }
        }
        return List.copyOf(names);
    }

    private static boolean isGeminiOnClasspath() {
        ClassLoader classLoader = AiProviderContextWiringTest.class.getClassLoader();
        return ClassUtils.isPresent(AiProviderConfigValidator.GOOGLE_CHAT_CLASS, classLoader)
                && ClassUtils.isPresent(AiProviderConfigValidator.GOOGLE_EMBEDDING_CLASS, classLoader);
    }

    private static <T extends ChatModel> T assertSingleChatModel(
            org.springframework.beans.factory.ListableBeanFactory context, Class<T> expectedType) {
        Map<String, ChatModel> beans = context.getBeansOfType(ChatModel.class);
        assertThat(beans).hasSize(1);
        ChatModel model = beans.values().iterator().next();
        assertThat(model).isInstanceOf(expectedType);
        return expectedType.cast(model);
    }

    private static <T extends EmbeddingModel> T assertSingleEmbeddingModel(
            org.springframework.beans.factory.ListableBeanFactory context, Class<T> expectedType) {
        Map<String, EmbeddingModel> beans = context.getBeansOfType(EmbeddingModel.class);
        assertThat(beans).hasSize(1);
        EmbeddingModel model = beans.values().iterator().next();
        assertThat(model).isInstanceOf(expectedType);
        return expectedType.cast(model);
    }

    private static void assertSingleChatModelByClassName(
            org.springframework.beans.factory.ListableBeanFactory context, String expectedClassName) {
        Map<String, ChatModel> beans = context.getBeansOfType(ChatModel.class);
        assertThat(beans).hasSize(1);
        ChatModel model = beans.values().iterator().next();
        assertThat(model.getClass().getName()).isEqualTo(expectedClassName);
    }

    private static void assertSingleEmbeddingModelByClassName(
            org.springframework.beans.factory.ListableBeanFactory context, String expectedClassName) {
        Map<String, EmbeddingModel> beans = context.getBeansOfType(EmbeddingModel.class);
        assertThat(beans).hasSize(1);
        EmbeddingModel model = beans.values().iterator().next();
        assertThat(model.getClass().getName()).isEqualTo(expectedClassName);
    }

    private static ClientOptions openAiClientOptions(Object model) {
        Object client = ReflectionTestUtils.getField(model, "openAiClient");
        assertThat(client).isNotNull();
        Object options = ReflectionTestUtils.getField(client, "clientOptions");
        assertThat(options).isInstanceOf(ClientOptions.class);
        return (ClientOptions) options;
    }

    @Configuration(proxyBeanMethods = false)
    @Import(AiAutoConfigurationSelector.class)
    static class AiAutoConfigurationImportConfig {
    }

    /**
     * Imports the candidate AI auto-configurations through Spring Boot's real
     * {@link AutoConfigurationImportSelector} so {@code spring.autoconfigure.exclude} is applied
     * just as in production (unlike {@link AutoConfigurations#of}, which bypasses exclusions).
     */
    static class AiAutoConfigurationSelector extends AutoConfigurationImportSelector {

        @Override
        protected AnnotationAttributes getAttributes(AnnotationMetadata metadata) {
            return null;
        }

        @Override
        protected List<String> getCandidateConfigurations(
                AnnotationMetadata metadata, AnnotationAttributes attributes) {
            return new ArrayList<>(ALL_AVAILABLE_AUTO_CONFIG_NAMES);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({
            AiProperties.class,
            AiHttpProperties.class,
            RagProperties.class,
            EmbeddingProperties.class
    })
    static class PropsConfig {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ProcessingProperties.class)
    static class ProcessingPropsConfig {
    }

    @Configuration(proxyBeanMethods = false)
    static class ModelVerifierConfig {

        @Bean
        static SmartInitializingSingleton aiModelBeanVerifier(ListableBeanFactory beanFactory) {
            return EmbeddingConfiguration.aiModelBeanVerifier(beanFactory);
        }
    }
}
