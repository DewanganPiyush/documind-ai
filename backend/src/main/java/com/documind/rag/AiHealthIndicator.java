package com.documind.rag;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.Objects;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Custom Actuator {@link HealthIndicator} reporting configured AI providers and the active embedding profile
 * without exposing credentials or issuing calls to paid cloud providers during health polling.
 *
 * <p>When {@code documind.ai.health.ollama-probe-enabled=true} and Ollama is selected for chat or embeddings,
 * performs a short-timeout {@code GET /api/tags} check.
 */
@Component("ai")
public class AiHealthIndicator implements HealthIndicator, DisposableBean {

    private final AiProperties aiProperties;
    private final AiHealthProperties healthProperties;
    private final ObjectProvider<ActiveEmbeddingProfile> activeProfileProvider;
    private final Environment environment;
    private final String ollamaBaseUrl;
    private final HttpClient httpClient;

    public AiHealthIndicator(AiProperties aiProperties,
            AiHealthProperties healthProperties,
            ObjectProvider<ActiveEmbeddingProfile> activeProfileProvider,
            Environment environment,
            @Value("${spring.ai.ollama.base-url:http://localhost:11434}") String ollamaBaseUrl) {
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.healthProperties = Objects.requireNonNull(healthProperties, "healthProperties must not be null");
        this.activeProfileProvider = Objects.requireNonNull(
                activeProfileProvider, "activeProfileProvider must not be null");
        this.environment = Objects.requireNonNull(environment, "environment must not be null");
        this.ollamaBaseUrl = ollamaBaseUrl == null ? "http://localhost:11434" : ollamaBaseUrl;
        this.httpClient = healthProperties.ollamaProbeEnabled()
                ? HttpClient.newBuilder()
                        .connectTimeout(healthProperties.ollamaProbeTimeout())
                        .build()
                : null;
    }

    @Override
    public Health health() {
        String chatProvider = normalize(aiProperties.chatProvider());
        String embeddingProvider = normalize(aiProperties.embeddingProvider());
        String chatModel = resolveChatModelName(chatProvider);
        ActiveEmbeddingProfile activeProfile = activeProfileProvider.getIfAvailable();

        Health.Builder builder = Health.up()
                .withDetail("chatProvider", chatProvider)
                .withDetail("chatModel", chatModel)
                .withDetail("embeddingProvider", embeddingProvider);

        if (activeProfile != null && activeProfile.profile() != null) {
            builder.withDetail("embeddingProfile", activeProfile.profile().label())
                    .withDetail("embeddingDimensions", activeProfile.profile().dimensions());
        } else {
            builder.withDetail("embeddingProfile", "unresolved");
        }

        if ("google-genai".equals(chatProvider)) {
            return builder.down()
                    .withDetail("chatEnabled", false)
                    .withDetail("probe", "disabled")
                    .withDetail("reason", "Chat provider google-genai is disabled (unbounded client timeouts)")
                    .build();
        }

        builder.withDetail("chatEnabled", true);

        if (!healthProperties.ollamaProbeEnabled()) {
            return builder.withDetail("probe", "disabled").build();
        }

        if (!"ollama".equals(chatProvider) && !"ollama".equals(embeddingProvider)) {
            return builder.withDetail("probe", "skipped-cloud-provider").build();
        }

        return probeOllama(builder);
    }

    private Health probeOllama(Health.Builder builder) {
        try {
            String normalizedBase = ollamaBaseUrl.endsWith("/")
                    ? ollamaBaseUrl.substring(0, ollamaBaseUrl.length() - 1)
                    : ollamaBaseUrl;
            HttpRequest request = HttpRequest.newBuilder(URI.create(normalizedBase + "/api/tags"))
                    .timeout(healthProperties.ollamaProbeTimeout())
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return builder.up().withDetail("probe", "ollama-ok").build();
            }
            return builder.down().withDetail("probe", "ollama-http-" + status).build();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return builder.down().withDetail("probe", "ollama-interrupted").build();
        } catch (Exception ex) {
            // Do not include raw exception messages or URLs in health details.
            return builder.down().withDetail("probe", "ollama-unreachable").build();
        }
    }

    private String resolveChatModelName(String chatProvider) {
        String key = switch (chatProvider) {
            case "ollama" -> "spring.ai.ollama.chat.options.model";
            case "openai", "groq" -> "spring.ai.openai.chat.options.model";
            case "google-genai" -> "spring.ai.google.genai.chat.options.model";
            default -> null;
        };
        if (key == null) {
            return "not-configured";
        }
        String value = environment.getProperty(key);
        return (value == null || value.isBlank()) ? "not-configured" : value;
    }

    private static String normalize(String provider) {
        return provider == null ? "unknown" : provider.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public void destroy() {
        if (httpClient != null) {
            httpClient.shutdownNow();
        }
    }
}
