package com.documind.rag;

import java.time.Duration;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryProperties;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the startup embedding validation. The {@link ActiveEmbeddingProfile} bean is created during context
 * refresh (after Flyway, because the repository depends on {@code JdbcTemplate}), so a failure stops the
 * application before the web server accepts requests.
 */
@Configuration(proxyBeanMethods = false)
public class EmbeddingConfiguration {

    @Bean
    ModelRevisionResolver modelRevisionResolver(@Value("${spring.ai.ollama.base-url}") String ollamaBaseUrl) {
        return new OllamaModelRevisionResolver(ollamaBaseUrl, Duration.ofSeconds(5));
    }

    @Bean
    ActiveEmbeddingProfile activeEmbeddingProfile(EmbeddingModel embeddingModel,
            EmbeddingProfileRepository repository, ModelRevisionResolver revisionResolver,
            AiProperties aiProperties, EmbeddingProperties embeddingProperties) {
        return new EmbeddingCompatibilityValidator(embeddingModel, repository, revisionResolver, aiProperties,
                embeddingProperties, EmbeddingCompatibilityValidator.Sleeper.threadSleeper())
                .validateAndResolve();
    }

    @Bean
    EmbeddingRetryPolicy embeddingRetryPolicy(ObjectProvider<SpringAiRetryProperties> retryPropertiesProvider) {
        SpringAiRetryProperties props = retryPropertiesProvider.getIfAvailable();
        if (props == null) {
            return new EmbeddingRetryPolicy(2, Duration.ofSeconds(2), 2.0, Duration.ofSeconds(10),
                    EmbeddingCompatibilityValidator.Sleeper.threadSleeper());
        }
        return new EmbeddingRetryPolicy(
                props.getMaxAttempts(),
                props.getBackoff().getInitialInterval(),
                props.getBackoff().getMultiplier(),
                props.getBackoff().getMaxInterval(),
                EmbeddingCompatibilityValidator.Sleeper.threadSleeper());
    }

    /** After auto-configuration, exactly one chat model and one embedding model must exist. */
    @Bean
    static SmartInitializingSingleton aiModelBeanVerifier(ListableBeanFactory beanFactory) {
        return () -> {
            requireExactlyOne(beanFactory, ChatModel.class, "chat", "AI_CHAT_PROVIDER");
            requireExactlyOne(beanFactory, EmbeddingModel.class, "embedding", "AI_EMBEDDING_PROVIDER");
        };
    }

    private static void requireExactlyOne(ListableBeanFactory beanFactory, Class<?> type, String kind,
            String variable) {
        String[] names = beanFactory.getBeanNamesForType(type);
        if (names.length != 1) {
            throw new IllegalStateException("Expected exactly one %s model, found %d %s. Check %s."
                    .formatted(kind, names.length, java.util.Arrays.toString(names), variable));
        }
    }
}
