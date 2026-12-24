package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.autoconfigure.SpringAiRetryAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.client.ResourceAccessException;

class ChatProviderTimeoutAndRetryTest {

    private final ApplicationContextRunner ollamaRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    HttpClientAutoConfiguration.class,
                    ImperativeHttpClientAutoConfiguration.class,
                    RestClientAutoConfiguration.class,
                    SpringAiRetryAutoConfiguration.class,
                    OllamaApiAutoConfiguration.class,
                    OllamaChatAutoConfiguration.class))
            .withUserConfiguration(
                    AiHttpPropsConfig.class, RagPropsConfig.class, ToolConfig.class,
                    AiHttpClientConfiguration.class, ChatConfiguration.class)
            .withPropertyValues(
                    "spring.http.clients.imperative.factory=jdk",
                    "spring.http.clients.connect-timeout=10s",
                    "spring.http.clients.read-timeout=5s",
                    "spring.ai.model.chat=ollama",
                    "spring.ai.ollama.chat.options.model=llama3.2:3b",
                    // Keep embedding retries at 2 (3 calls) to prove ChatConfiguration isolates chat retries to 1 (2 calls).
                    "spring.ai.retry.max-attempts=2",
                    "spring.ai.retry.on-http-codes=408,429",
                    "documind.ai.http.connect-timeout=10s",
                    "documind.ai.http.read-timeout=5s",
                    "documind.ai.http.overall-timeout=400ms",
                    "documind.rag.top-k=5",
                    "documind.rag.similarity-threshold=0.55",
                    "documind.rag.max-context-chars=8000",
                    "documind.rag.max-history-messages=4",
                    "documind.rag.require-citations=true",
                    "documind.rag.snippet-max-chars=300",
                    "documind.rag.chat-max-retries=1",
                    "documind.rag.chat-retry-backoff=20ms",
                    "documind.rag.canary-token=CANARY");

    private final ApplicationContextRunner openAiRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OpenAiChatAutoConfiguration.class))
            .withUserConfiguration(AiHttpPropsConfig.class, ToolConfig.class, AiHttpClientConfiguration.class)
            .withPropertyValues(
                    "spring.ai.model.chat=openai",
                    "spring.ai.openai.chat.api-key=test-only-key",
                    "spring.ai.openai.chat.options.model=gpt-4o-mini",
                    "documind.ai.http.connect-timeout=1500ms",
                    "documind.ai.http.read-timeout=5s",
                    "documind.ai.http.overall-timeout=5s");

    @Test
    void ollamaChatUsesTwoTotalAttemptsAndFailsFastOn400() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/chat", exchange -> {
            int attempt = calls.incrementAndGet();
            drainBody(exchange);
            if (attempt == 1) {
                writeJson(exchange, 503, "{\"error\":\"temporarily unavailable\"}");
            } else {
                writeJson(exchange, 200, ollamaChatJson("ok"));
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ollamaRunner.withPropertyValues(
                            "spring.ai.ollama.base-url=" + baseUrl,
                            "documind.ai.http.overall-timeout=5s")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        ChatModel model = context.getBean(OllamaChatModel.class);
                        assertThat(model.call("hello")).isEqualTo("ok");
                        assertThat(calls.get()).isEqualTo(2);
                    });

            // Permanent 503 must stop at exactly 2 attempts (1 initial + 1 retry).
            calls.set(0);
            server.removeContext("/api/chat");
            server.createContext("/api/chat", exchange -> {
                calls.incrementAndGet();
                drainBody(exchange);
                writeJson(exchange, 503, "{\"error\":\"down\"}");
            });
            ollamaRunner.withPropertyValues(
                            "spring.ai.ollama.base-url=" + baseUrl,
                            "documind.ai.http.overall-timeout=5s")
                    .run(context -> {
                        ChatModel model = context.getBean(OllamaChatModel.class);
                        assertThatThrownBy(() -> model.call("hello")).isInstanceOf(RuntimeException.class);
                        assertThat(calls.get()).isEqualTo(2);
                    });

            // 400 fails fast without retry.
            calls.set(0);
            server.removeContext("/api/chat");
            server.createContext("/api/chat", exchange -> {
                calls.incrementAndGet();
                drainBody(exchange);
                writeJson(exchange, 400, "{\"error\":\"bad request\"}");
            });
            ollamaRunner.withPropertyValues(
                            "spring.ai.ollama.base-url=" + baseUrl,
                            "documind.ai.http.overall-timeout=5s")
                    .run(context -> {
                        ChatModel model = context.getBean(OllamaChatModel.class);
                        assertThatThrownBy(() -> model.call("hello"))
                                .isInstanceOf(NonTransientAiException.class);
                        assertThat(calls.get()).isEqualTo(1);
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void ollamaChatAbortsTricklingResponseWithinOverallDeadline() throws Exception {
        CountDownLatch disconnected = new CountDownLatch(1);
        try (ServerSocket serverSocket = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread serverThread = startTricklingServer(serverSocket, disconnected);
            try {
                String baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
                ollamaRunner.withPropertyValues(
                                "spring.ai.ollama.base-url=" + baseUrl,
                                "documind.rag.chat-max-retries=0")
                        .run(context -> {
                            OllamaChatModel model = context.getBean(OllamaChatModel.class);
                            long startNanos = System.nanoTime();
                            assertThatThrownBy(() -> model.call(new Prompt("trickle")))
                                    .isInstanceOf(ResourceAccessException.class)
                                    .hasCauseInstanceOf(HttpTimeoutException.class);
                            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                            assertThat(elapsedMs).isLessThan(2000L);
                        });
                assertThat(disconnected.await(2, TimeUnit.SECONDS)).isTrue();
            } finally {
                serverSocket.close();
                serverThread.join(2000);
            }
        }
    }

    @Test
    void openAiAndGroqChatBindTimeoutAndMaxRetriesOneAndEnforceConnectTimeout() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/openai/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            drainBody(exchange);
            exchange.getResponseHeaders().add("Retry-After-Ms", "20");
            writeJson(exchange, 500, "{\"error\":{\"message\":\"boom\"}}");
        });
        server.start();
        try {
            String groqStyleBaseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/openai/v1";
            openAiRunner.withUserConfiguration(ConnectTimeoutProbeConfig.class)
                    .withPropertyValues(
                            "spring.ai.openai.chat.base-url=" + groqStyleBaseUrl,
                            "spring.ai.openai.chat.max-retries=1",
                            "spring.ai.openai.chat.timeout=5s")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        ConnectTimeoutProbeConfig.CAPTURED_CONNECT_TIMEOUT_MS.set(-1);
                        OpenAiChatModel model = context.getBean(OpenAiChatModel.class);
                        assertThatThrownBy(() -> model.call("fail"))
                                .isInstanceOf(RuntimeException.class);
                        assertThat(calls.get())
                                .as("max-retries=1 must produce exactly 2 total HTTP attempts")
                                .isEqualTo(2);
                        assertThat(ConnectTimeoutProbeConfig.CAPTURED_CONNECT_TIMEOUT_MS.get())
                                .isEqualTo(1500);
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiChatTimeoutAbortsTricklingServer() throws Exception {
        CountDownLatch disconnected = new CountDownLatch(1);
        AtomicInteger chunksWritten = new AtomicInteger();
        try (ServerSocket serverSocket = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread serverThread = startTricklingServer(serverSocket, disconnected, chunksWritten);
            try {
                String baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/v1";
                openAiRunner.withUserConfiguration(TimeoutProbeConfig.class)
                        .withPropertyValues(
                                "spring.ai.openai.chat.base-url=" + baseUrl,
                                "spring.ai.openai.chat.max-retries=0",
                                "spring.ai.openai.chat.timeout=400ms")
                        .run(context -> {
                            TimeoutProbeConfig.reset();
                            OpenAiChatModel model = context.getBean(OpenAiChatModel.class);
                            assertThatThrownBy(() -> model.call("trickle"))
                                    .isInstanceOf(RuntimeException.class);
                            long httpStartNanos = TimeoutProbeConfig.HTTP_STARTED_NANOS.get();
                            assertThat(httpStartNanos).isPositive();
                            long httpElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - httpStartNanos);
                            assertThat(TimeoutProbeConfig.CALL_TIMEOUT_MS.get()).isEqualTo(400);
                            assertThat(TimeoutProbeConfig.READ_TIMEOUT_MS.get()).isEqualTo(400);
                            assertThat(httpElapsedMs).isLessThan(5000L);
                            assertThat(chunksWritten.get()).isLessThan(100);
                        });
                assertThat(disconnected.await(2, TimeUnit.SECONDS)).isTrue();
            } finally {
                serverSocket.close();
                serverThread.join(2000);
            }
        }
    }

    private static Thread startTricklingServer(ServerSocket serverSocket, CountDownLatch disconnected) {
        return startTricklingServer(serverSocket, disconnected, new AtomicInteger());
    }

    private static Thread startTricklingServer(ServerSocket serverSocket, CountDownLatch disconnected,
            AtomicInteger chunksWritten) {
        Thread serverThread = new Thread(() -> {
            try (Socket client = serverSocket.accept()) {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    // consume headers
                }
                OutputStream out = client.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/json\r\n"
                        + "Transfer-Encoding: chunked\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                byte[] chunk = "1\r\n \r\n".getBytes(StandardCharsets.US_ASCII);
                for (int i = 0; i < 500; i++) {
                    out.write(chunk);
                    out.flush();
                    chunksWritten.incrementAndGet();
                    Thread.sleep(40);
                }
            } catch (IOException | InterruptedException expected) {
                disconnected.countDown();
            } finally {
                disconnected.countDown();
            }
        }, "chat-trickling-server");
        serverThread.setDaemon(true);
        serverThread.start();
        return serverThread;
    }

    private static void drainBody(HttpExchange exchange) throws IOException {
        exchange.getRequestBody().readAllBytes();
    }

    private static void writeJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String ollamaChatJson(String content) {
        return "{\"model\":\"llama3.2:3b\",\"created_at\":\"2026-12-24T12:00:00Z\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},"
                + "\"done\":true,\"done_reason\":\"stop\"}";
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiHttpProperties.class)
    static class AiHttpPropsConfig {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RagProperties.class)
    static class RagPropsConfig {
    }

    @Configuration(proxyBeanMethods = false)
    static class ToolConfig {
        @Bean
        ToolCallingManager toolCallingManager() {
            return ToolCallingManager.builder().build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ConnectTimeoutProbeConfig {
        static final AtomicInteger CAPTURED_CONNECT_TIMEOUT_MS = new AtomicInteger(-1);

        @Bean
        @Order(Ordered.LOWEST_PRECEDENCE)
        OpenAiHttpClientBuilderCustomizer connectTimeoutProbeCustomizer() {
            return builder -> builder.interceptor(chain -> {
                CAPTURED_CONNECT_TIMEOUT_MS.set(chain.connectTimeoutMillis());
                return chain.proceed(chain.request());
            });
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TimeoutProbeConfig {
        static final AtomicInteger CALL_TIMEOUT_MS = new AtomicInteger(-1);
        static final AtomicInteger READ_TIMEOUT_MS = new AtomicInteger(-1);
        static final AtomicLong HTTP_STARTED_NANOS = new AtomicLong(-1L);

        static void reset() {
            CALL_TIMEOUT_MS.set(-1);
            READ_TIMEOUT_MS.set(-1);
            HTTP_STARTED_NANOS.set(-1L);
        }

        @Bean
        @Order(Ordered.LOWEST_PRECEDENCE)
        OpenAiHttpClientBuilderCustomizer timeoutProbeCustomizer() {
            return builder -> builder.interceptor(chain -> {
                CALL_TIMEOUT_MS.set(chain.call().timeout().timeoutNanos() > 0
                        ? (int) TimeUnit.NANOSECONDS.toMillis(chain.call().timeout().timeoutNanos()) : 0);
                READ_TIMEOUT_MS.set(chain.readTimeoutMillis());
                HTTP_STARTED_NANOS.set(System.nanoTime());
                return chain.proceed(chain.request());
            });
        }
    }
}
