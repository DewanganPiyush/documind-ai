package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.mock.env.MockEnvironment;

class AiHealthIndicatorTest {

    private static final String SECRET_KEY = "sk-must-never-appear-in-health";

    private static ActiveEmbeddingProfile activeProfile(String provider, String model) {
        return new ActiveEmbeddingProfile(new EmbeddingProfile(
                1L, provider, model, "ollama".equals(provider) ? "sha256:abcdef0123456789" : null,
                768, "search_document: ", "doc-v1", "search_query: ", "query-v1"));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ActiveEmbeddingProfile> providerOf(ActiveEmbeddingProfile profile) {
        ObjectProvider<ActiveEmbeddingProfile> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(profile);
        return provider;
    }

    @Test
    void reportsOllamaConfigurationWithoutCallingServerWhenProbeDisabled() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = startServer(200, 0, hits);
        AiHealthIndicator indicator = new AiHealthIndicator(
                new AiProperties("ollama", "ollama"),
                new AiHealthProperties(false, Duration.ofSeconds(1)),
                providerOf(activeProfile("ollama", "nomic-embed-text")),
                new MockEnvironment().withProperty("spring.ai.ollama.chat.options.model", "llama3.2:3b"),
                baseUrl(server));
        try {
            Health health = indicator.health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails())
                    .containsEntry("chatProvider", "ollama")
                    .containsEntry("chatModel", "llama3.2:3b")
                    .containsEntry("chatEnabled", true)
                    .containsEntry("embeddingProvider", "ollama")
                    .containsEntry("embeddingDimensions", 768)
                    .containsEntry("probe", "disabled");
            assertThat(health.getDetails().get("embeddingProfile").toString())
                    .contains("ollama/nomic-embed-text@sha256:abcdef012345");
            assertThat(hits.get()).isZero();
        } finally {
            indicator.destroy();
            server.stop(0);
        }
    }

    @Test
    void neverProbesCloudProvidersAndNeverLeaksSecrets() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.ai.openai.chat.api-key", SECRET_KEY)
                .withProperty("spring.ai.openai.chat.options.model", "gpt-4o-mini")
                .withProperty("spring.ai.openai.embedding.api-key", SECRET_KEY);

        AiHealthIndicator openAi = new AiHealthIndicator(
                new AiProperties("openai", "openai"),
                new AiHealthProperties(true, Duration.ofSeconds(1)),
                providerOf(activeProfile("openai", "text-embedding-3-small")),
                env,
                "http://127.0.0.1:1");
        try {
            Health health = openAi.health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails())
                    .containsEntry("chatProvider", "openai")
                    .containsEntry("embeddingProvider", "openai")
                    .containsEntry("probe", "skipped-cloud-provider");
            assertThat(health.getDetails().toString()).doesNotContain(SECRET_KEY);
        } finally {
            openAi.destroy();
        }

        AiHealthIndicator groq = new AiHealthIndicator(
                new AiProperties("groq", "openai"),
                new AiHealthProperties(true, Duration.ofSeconds(1)),
                providerOf(activeProfile("openai", "text-embedding-3-small")),
                env,
                "http://127.0.0.1:1");
        try {
            Health health = groq.health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails())
                    .containsEntry("chatProvider", "groq")
                    .containsEntry("probe", "skipped-cloud-provider");
            assertThat(health.getDetails().toString()).doesNotContain(SECRET_KEY);
        } finally {
            groq.destroy();
        }
    }

    @Test
    void reportsGeminiChatDisabledAsDownWithoutLeakingApiKey() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.ai.google.genai.api-key", SECRET_KEY)
                .withProperty("spring.ai.google.genai.chat.options.model", "gemini-2.5-flash");

        AiHealthIndicator indicator = new AiHealthIndicator(
                new AiProperties("google-genai", "ollama"),
                new AiHealthProperties(true, Duration.ofSeconds(1)),
                providerOf(activeProfile("ollama", "nomic-embed-text")),
                env,
                "http://127.0.0.1:1");
        try {
            Health health = indicator.health();
            assertThat(health.getStatus()).isEqualTo(Status.DOWN);
            assertThat(health.getDetails())
                    .containsEntry("chatProvider", "google-genai")
                    .containsEntry("chatEnabled", false)
                    .containsEntry("probe", "disabled");
            assertThat(health.getDetails().toString()).doesNotContain(SECRET_KEY);
        } finally {
            indicator.destroy();
        }
    }

    @Test
    void optionalOllamaProbeReportsUpOn200AndDownOn500OrTimeout() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer okServer = startServer(200, 0, hits);
        AiHealthIndicator okIndicator = new AiHealthIndicator(
                new AiProperties("ollama", "ollama"),
                new AiHealthProperties(true, Duration.ofSeconds(2)),
                providerOf(activeProfile("ollama", "nomic-embed-text")),
                new MockEnvironment().withProperty("spring.ai.ollama.chat.options.model", "llama3.2:3b"),
                baseUrl(okServer));
        try {
            Health health = okIndicator.health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsEntry("probe", "ollama-ok");
            assertThat(hits.get()).isEqualTo(1);
        } finally {
            okIndicator.destroy();
            okServer.stop(0);
        }

        HttpServer failServer = startServer(500, 0, hits);
        AiHealthIndicator failIndicator = new AiHealthIndicator(
                new AiProperties("ollama", "ollama"),
                new AiHealthProperties(true, Duration.ofSeconds(2)),
                providerOf(activeProfile("ollama", "nomic-embed-text")),
                new MockEnvironment(),
                baseUrl(failServer));
        try {
            Health health = failIndicator.health();
            assertThat(health.getStatus()).isEqualTo(Status.DOWN);
            assertThat(health.getDetails()).containsEntry("probe", "ollama-http-500");
        } finally {
            failIndicator.destroy();
            failServer.stop(0);
        }

        HttpServer slowServer = startServer(200, 1500, hits);
        AiHealthIndicator timeoutIndicator = new AiHealthIndicator(
                new AiProperties("ollama", "ollama"),
                new AiHealthProperties(true, Duration.ofMillis(250)),
                providerOf(activeProfile("ollama", "nomic-embed-text")),
                new MockEnvironment(),
                baseUrl(slowServer));
        try {
            long startNanos = System.nanoTime();
            Health health = timeoutIndicator.health();
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
            assertThat(health.getStatus()).isEqualTo(Status.DOWN);
            assertThat(health.getDetails()).containsEntry("probe", "ollama-unreachable");
            assertThat(elapsedMs).isLessThan(1400L);
        } finally {
            timeoutIndicator.destroy();
            slowServer.stop(0);
        }
    }

    private static HttpServer startServer(int status, long delayMs, AtomicInteger hits) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/tags", exchange -> {
            hits.incrementAndGet();
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                    return;
                }
            }
            byte[] body = "{\"models\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static String baseUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
