package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
    void nullNamesOrConfiguredValuesNeverMatch() {
        assertThat(OllamaModelRevisionResolver.matches(null, "nomic-embed-text")).isFalse();
        assertThat(OllamaModelRevisionResolver.matches("nomic-embed-text", null)).isFalse();
        assertThat(OllamaModelRevisionResolver.matches(null, null)).isFalse();
    }

    @Test
    void otherProvidersExposeNoRevision() {
        OllamaModelRevisionResolver resolver =
                new OllamaModelRevisionResolver("http://localhost:1", Duration.ofMillis(100));

        assertThat(resolver.resolve("openai", "text-embedding-3-small")).isEmpty();
        assertThat(resolver.resolve("google-genai", "some-model")).isEmpty();
    }

    @Test
    void resolvesBareDigestByNameAndAddsSha256Prefix() throws IOException {
        String json = """
                {
                  "models": [
                    {"name": "nomic-embed-text:latest", "model": "other", "digest": "abc123def456"}
                  ]
                }
                """;
        withTagsServer(json, baseUrl -> {
            OllamaModelRevisionResolver resolver = new OllamaModelRevisionResolver(baseUrl, Duration.ofSeconds(2));
            assertThat(resolver.resolve("ollama", "nomic-embed-text")).contains("sha256:abc123def456");
        });
    }

    @Test
    void resolvesPrefixedDigestByModelFieldAndSkipsBlankDigests() throws IOException {
        String json = """
                {
                  "models": [
                    {"name": "nomic-embed-text:v2", "model": "nomic-embed-text:v2", "digest": "   "},
                    {"name": "alias-entry", "model": "nomic-embed-text:v2", "digest": "sha256:existing999"}
                  ]
                }
                """;
        withTagsServer(json, baseUrl -> {
            OllamaModelRevisionResolver resolver = new OllamaModelRevisionResolver(baseUrl, Duration.ofSeconds(2));
            assertThat(resolver.resolve("ollama", "nomic-embed-text:v2")).contains("sha256:existing999");
        });
    }

    @Test
    void failsClearlyWhenModelIsMissingOrTagsPayloadIsEmpty() throws IOException {
        withTagsServer("{\"models\": [{\"name\": \"llama3.2:3b\", \"digest\": \"aaa\"}]}", baseUrl -> {
            OllamaModelRevisionResolver resolver = new OllamaModelRevisionResolver(baseUrl, Duration.ofSeconds(2));
            assertThatThrownBy(() -> resolver.resolve("ollama", "nomic-embed-text"))
                    .isInstanceOf(EmbeddingConfigurationException.class)
                    .hasMessageContaining("ollama pull nomic-embed-text");
        });

        withTagsServer("{}", baseUrl -> {
            OllamaModelRevisionResolver resolver = new OllamaModelRevisionResolver(baseUrl, Duration.ofSeconds(2));
            assertThatThrownBy(() -> resolver.resolve("ollama", "nomic-embed-text"))
                    .isInstanceOf(EmbeddingConfigurationException.class)
                    .hasMessageContaining("ollama pull nomic-embed-text");
        });
    }

    @FunctionalInterface
    private interface ServerConsumer {
        void accept(String baseUrl) throws IOException;
    }

    private static void withTagsServer(String responseBody, ServerConsumer consumer) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
        server.createContext("/api/tags", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            consumer.accept("http://127.0.0.1:" + server.getAddress().getPort());
        } finally {
            server.stop(0);
        }
    }
}
