package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.openai.core.RequestOptions;
import com.openai.core.Sleeper;
import com.openai.core.http.HttpClient;
import com.openai.core.http.HttpMethod;
import com.openai.core.http.HttpRequest;
import com.openai.core.http.HttpResponse;
import com.openai.core.http.RetryingHttpClient;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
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
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;

class EmbeddingProviderTimeoutAndRetryTest {

    private static final int DIMENSIONS = 768;

    private final ApplicationContextRunner ollamaRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    HttpClientAutoConfiguration.class,
                    ImperativeHttpClientAutoConfiguration.class,
                    RestClientAutoConfiguration.class,
                    SpringAiRetryAutoConfiguration.class,
                    OllamaApiAutoConfiguration.class,
                    OllamaEmbeddingAutoConfiguration.class))
            .withUserConfiguration(AiHttpPropsConfig.class, AiHttpClientConfiguration.class)
            .withPropertyValues(
                    "spring.http.clients.imperative.factory=jdk",
                    "spring.http.clients.connect-timeout=10s",
                    "spring.http.clients.read-timeout=5s",
                    "spring.ai.model.embedding=ollama",
                    "spring.ai.ollama.embedding.options.model=nomic-embed-text",
                    "spring.ai.retry.max-attempts=2",
                    "spring.ai.retry.on-http-codes=408,429",
                    "spring.ai.retry.backoff.initial-interval=20ms",
                    "spring.ai.retry.backoff.multiplier=2",
                    "spring.ai.retry.backoff.max-interval=100ms",
                    "documind.ai.http.connect-timeout=10s",
                    "documind.ai.http.read-timeout=5s",
                    "documind.ai.http.overall-timeout=400ms");

    private final ApplicationContextRunner openAiRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OpenAiEmbeddingAutoConfiguration.class))
            .withUserConfiguration(AiHttpPropsConfig.class, AiHttpClientConfiguration.class)
            .withPropertyValues(
                    "spring.ai.model.embedding=openai",
                    "spring.ai.openai.embedding.api-key=test-only-key",
                    "spring.ai.openai.embedding.options.model=text-embedding-3-small",
                    "spring.ai.openai.embedding.options.dimensions=768",
                    "documind.ai.http.connect-timeout=1500ms",
                    "documind.ai.http.read-timeout=5s",
                    "documind.ai.http.overall-timeout=5s");

    @Test
    void ollamaUsesJdkHttpClientFactoryNotReactor() {
        ollamaRunner.withPropertyValues("spring.ai.ollama.base-url=http://127.0.0.1:1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ClientHttpRequestFactory.class))
                            .isInstanceOf(JdkClientHttpRequestFactory.class);
                    assertThat(context.getBean(EmbeddingModel.class))
                            .isInstanceOf(OllamaEmbeddingModel.class);
                });
    }

    @Test
    void ollamaOverallDeadlineAbortsTricklingResponseAndClosesSocket() throws Exception {
        CountDownLatch serverDisconnected = new CountDownLatch(1);
        try (ServerSocket serverSocket = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread serverThread = startTricklingServer(serverSocket, serverDisconnected);
            try {
                String baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
                ollamaRunner.withPropertyValues("spring.ai.ollama.base-url=" + baseUrl)
                        .run(context -> {
                            OllamaEmbeddingModel model = context.getBean(OllamaEmbeddingModel.class);
                            long startNanos = System.nanoTime();

                            assertThatThrownBy(() -> model.embed("trickle test"))
                                    .isInstanceOf(ResourceAccessException.class)
                                    .hasCauseInstanceOf(HttpTimeoutException.class);

                            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                            assertThat(elapsedMs).isLessThan(2000L);
                            assertThat(Thread.currentThread().isInterrupted()).isFalse();
                        });

                assertThat(serverDisconnected.await(2, TimeUnit.SECONDS))
                        .as("server should observe client disconnect after overall deadline expires")
                        .isTrue();
            } finally {
                serverSocket.close();
                serverThread.join(2000);
            }
        }
    }

    @Test
    void ollamaOverallDeadlineAbortsStalledHeadersAndClosesSocket() throws Exception {
        CountDownLatch serverClosed = new CountDownLatch(1);
        try (ServerSocket serverSocket = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread serverThread = new Thread(() -> {
                try (Socket client = serverSocket.accept()) {
                    consumeRequestHeaders(client);
                    // Never send a response header; wait until client closes the socket.
                    byte[] buf = new byte[64];
                    while (client.getInputStream().read(buf) != -1) {
                        // drain until EOF
                    }
                    serverClosed.countDown();
                } catch (IOException expected) {
                    serverClosed.countDown();
                }
            }, "stalled-headers-server");
            serverThread.setDaemon(true);
            serverThread.start();

            try {
                String baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
                ollamaRunner.withPropertyValues("spring.ai.ollama.base-url=" + baseUrl)
                        .run(context -> {
                            OllamaEmbeddingModel model = context.getBean(OllamaEmbeddingModel.class);
                            long startNanos = System.nanoTime();

                            assertThatThrownBy(() -> model.embed("stalled headers"))
                                    .isInstanceOf(ResourceAccessException.class)
                                    .hasCauseInstanceOf(HttpTimeoutException.class);

                            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                            assertThat(elapsedMs).isLessThan(2000L);
                            assertThat(Thread.currentThread().isInterrupted()).isFalse();
                        });

                assertThat(serverClosed.await(2, TimeUnit.SECONDS)).isTrue();
            } finally {
                serverSocket.close();
                serverThread.join(2000);
            }
        }
    }

    @Test
    void ollamaRetries429And503ViaEmbeddingServiceAndFailsFastOn400() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/embed", exchange -> {
            int attempt = calls.incrementAndGet();
            drainBody(exchange);
            if (attempt == 1) {
                writeJson(exchange, 429, "{\"error\":\"rate limited\"}");
            } else if (attempt == 2) {
                writeJson(exchange, 503, "{\"error\":\"temporarily unavailable\"}");
            } else {
                writeJson(exchange, 200, ollamaEmbeddingJson(DIMENSIONS));
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ollamaRunner.withPropertyValues(
                            "spring.ai.ollama.base-url=" + baseUrl,
                            "documind.ai.http.overall-timeout=5s")
                    .run(context -> {
                        OllamaEmbeddingModel model = context.getBean(OllamaEmbeddingModel.class);
                        EmbeddingService service = embeddingService(model, "ollama", 2);

                        float[] vector = service.embedQuery("hello");

                        assertThat(vector).hasSize(DIMENSIONS);
                        assertThat(calls.get()).isEqualTo(3);
                    });

            calls.set(0);
            server.removeContext("/api/embed");
            server.createContext("/api/embed", exchange -> {
                calls.incrementAndGet();
                drainBody(exchange);
                writeJson(exchange, 400, "{\"error\":\"bad request\"}");
            });

            ollamaRunner.withPropertyValues(
                            "spring.ai.ollama.base-url=" + baseUrl,
                            "documind.ai.http.overall-timeout=5s")
                    .run(context -> {
                        OllamaEmbeddingModel model = context.getBean(OllamaEmbeddingModel.class);
                        EmbeddingService service = embeddingService(model, "ollama", 2);

                        assertThatThrownBy(() -> service.embedQuery("bad"))
                                .isInstanceOf(NonTransientAiException.class);
                        assertThat(calls.get()).isEqualTo(1);
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiRetriesHonorRetryAfterMsNoDoubleRetriesAndEnforceConnectTimeout() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            int attempt = calls.incrementAndGet();
            drainBody(exchange);
            if (attempt == 1) {
                exchange.getResponseHeaders().add("Retry-After-Ms", "50");
                writeJson(exchange, 429, "{\"error\":{\"message\":\"rate limited\"}}");
            } else if (attempt == 2) {
                exchange.getResponseHeaders().add("Retry-After-Ms", "50");
                writeJson(exchange, 500, "{\"error\":{\"message\":\"server error\"}}");
            } else {
                writeJson(exchange, 200, openAiEmbeddingJson(DIMENSIONS));
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            openAiRunner.withUserConfiguration(ConnectTimeoutProbeConfig.class)
                    .withPropertyValues(
                            "spring.ai.openai.embedding.base-url=" + baseUrl,
                            "spring.ai.openai.embedding.max-retries=2",
                            "spring.ai.openai.embedding.timeout=5s")
                    .run(context -> {
                        OpenAiEmbeddingModel model = context.getBean(OpenAiEmbeddingModel.class);
                        ConnectTimeoutProbeConfig.CAPTURED_CONNECT_TIMEOUT_MS.set(-1);
                        EmbeddingService service = embeddingService(model, "openai", 2);

                        float[] vector = service.embedQuery("hello");

                        assertThat(vector).hasSize(DIMENSIONS);
                        assertThat(calls.get()).isEqualTo(3);
                        assertThat(ConnectTimeoutProbeConfig.CAPTURED_CONNECT_TIMEOUT_MS.get())
                                .as("OkHttp interceptor must enforce configured connect timeout after newCall")
                                .isEqualTo(1500);
                    });

            // Permanent 500 must stop at exactly 3 SDK attempts (no double retries from EmbeddingService).
            calls.set(0);
            server.removeContext("/v1/embeddings");
            server.createContext("/v1/embeddings", exchange -> {
                calls.incrementAndGet();
                drainBody(exchange);
                exchange.getResponseHeaders().add("Retry-After-Ms", "10");
                writeJson(exchange, 500, "{\"error\":{\"message\":\"boom\"}}");
            });
            openAiRunner.withPropertyValues(
                            "spring.ai.openai.embedding.base-url=" + baseUrl,
                            "spring.ai.openai.embedding.max-retries=2",
                            "spring.ai.openai.embedding.timeout=5s")
                    .run(context -> {
                        OpenAiEmbeddingModel model = context.getBean(OpenAiEmbeddingModel.class);
                        EmbeddingService service = embeddingService(model, "openai", 2);

                        assertThatThrownBy(() -> service.embedQuery("fail"))
                                .isInstanceOf(RuntimeException.class);
                        assertThat(calls.get()).isEqualTo(3);
                    });

            // 401 must not be retried.
            calls.set(0);
            server.removeContext("/v1/embeddings");
            server.createContext("/v1/embeddings", exchange -> {
                calls.incrementAndGet();
                drainBody(exchange);
                writeJson(exchange, 401, "{\"error\":{\"message\":\"unauthorized\"}}");
            });
            openAiRunner.withPropertyValues(
                            "spring.ai.openai.embedding.base-url=" + baseUrl,
                            "spring.ai.openai.embedding.max-retries=2",
                            "spring.ai.openai.embedding.timeout=5s")
                    .run(context -> {
                        OpenAiEmbeddingModel model = context.getBean(OpenAiEmbeddingModel.class);
                        assertThatThrownBy(() -> model.embed("unauthorized"))
                                .isInstanceOf(RuntimeException.class);
                        assertThat(calls.get()).isEqualTo(1);
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiOverallRequestTimeoutAbortsTricklingServer() throws Exception {
        CountDownLatch serverDisconnected = new CountDownLatch(1);
        try (ServerSocket serverSocket = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread serverThread = startTricklingServer(serverSocket, serverDisconnected);
            try {
                String baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/v1";
                openAiRunner.withPropertyValues(
                                "spring.ai.openai.embedding.base-url=" + baseUrl,
                                "spring.ai.openai.embedding.max-retries=0",
                                "spring.ai.openai.embedding.timeout=400ms",
                                "documind.ai.http.overall-timeout=400ms")
                        .run(context -> {
                            OpenAiEmbeddingModel model = context.getBean(OpenAiEmbeddingModel.class);
                            long startNanos = System.nanoTime();

                            assertThatThrownBy(() -> model.embed("trickle"))
                                    .isInstanceOf(RuntimeException.class);

                            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                            assertThat(elapsedMs).isLessThan(2000L);
                        });

                assertThat(serverDisconnected.await(2, TimeUnit.SECONDS)).isTrue();
            } finally {
                serverSocket.close();
                serverThread.join(2000);
            }
        }
    }

    @Test
    void openAiSdkRetryingHttpClientClampsAllRetryAfterFormsTo8Seconds() throws Exception {
        Instant fixedNow = Instant.parse("2026-12-24T12:00:00Z");
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);
        String oneHourLaterHttpDate = DateTimeFormatter.RFC_1123_DATE_TIME
                .format(ZonedDateTime.ofInstant(fixedNow.plus(Duration.ofHours(1)), ZoneOffset.UTC));

        assertThat(runOpenAiSdkRetryTest("Retry-After", "120", fixedClock))
                .containsExactly(Duration.ofSeconds(8), Duration.ofSeconds(8));
        assertThat(runOpenAiSdkRetryTest("Retry-After-Ms", "60000", fixedClock))
                .containsExactly(Duration.ofSeconds(8), Duration.ofSeconds(8));
        assertThat(runOpenAiSdkRetryTest("Retry-After", oneHourLaterHttpDate, fixedClock))
                .containsExactly(Duration.ofSeconds(8), Duration.ofSeconds(8));

        List<Duration> exponential = runOpenAiSdkRetryTest(null, null, fixedClock);
        assertThat(exponential).hasSize(2);
        assertThat(exponential.get(0)).isBetween(Duration.ofMillis(375), Duration.ofMillis(500));
        assertThat(exponential.get(1)).isBetween(Duration.ofMillis(750), Duration.ofMillis(1000));
    }

    private static List<Duration> runOpenAiSdkRetryTest(String headerName, String headerValue, Clock clock)
            throws IOException {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/test", exchange -> {
            calls.incrementAndGet();
            drainBody(exchange);
            if (headerName != null) {
                exchange.getResponseHeaders().add(headerName, headerValue);
            }
            writeJson(exchange, 429, "{\"error\":\"rate limit\"}");
        });
        server.start();
        List<Duration> recordedSleeps = new ArrayList<>();
        try (SpringAiOpenAiHttpClient rawClient = SpringAiOpenAiHttpClient.builder()
                .timeout(Duration.ofSeconds(5))
                .build();
                HttpClient retryingClient = RetryingHttpClient.builder()
                        .httpClient(rawClient)
                        .clock(clock)
                        .maxRetries(2)
                        .sleeper(new Sleeper() {
                            @Override
                            public void sleep(Duration duration) {
                                recordedSleeps.add(duration);
                            }

                            @Override
                            public CompletableFuture<Void> sleepAsync(Duration duration) {
                                recordedSleeps.add(duration);
                                return CompletableFuture.completedFuture(null);
                            }

                            @Override
                            public void close() {
                            }
                        })
                        .build()) {
            HttpRequest request = HttpRequest.builder()
                    .method(HttpMethod.GET)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .addPathSegment("test")
                    .build();
            try (HttpResponse response = retryingClient.execute(request, RequestOptions.none())) {
                assertThat(response.statusCode()).isEqualTo(429);
            }
            assertThat(calls.get()).isEqualTo(3);
            return recordedSleeps;
        } finally {
            server.stop(0);
        }
    }

    private static EmbeddingService embeddingService(EmbeddingModel model, String provider, int maxRetries) {
        EmbeddingProfile profile = new EmbeddingProfile(1L, provider, "test-model", null,
                DIMENSIONS, null, EmbeddingProfile.DOCUMENT_PREPROCESSING_VERSION,
                null, EmbeddingProfile.QUERY_PREPROCESSING_VERSION);
        EmbeddingProperties props = new EmbeddingProperties("test-model", DIMENSIONS, "", "", 32,
                new EmbeddingProperties.Probe(1, Duration.ofMillis(10)));
        EmbeddingRetryPolicy policy = new EmbeddingRetryPolicy(
                maxRetries, Duration.ofMillis(20), 2.0, Duration.ofMillis(100), d -> { });
        return new EmbeddingService(model, new ActiveEmbeddingProfile(profile), props, policy);
    }

    private static Thread startTricklingServer(ServerSocket serverSocket, CountDownLatch disconnected) {
        Thread serverThread = new Thread(() -> {
            try (Socket client = serverSocket.accept()) {
                consumeRequestHeaders(client);
                OutputStream out = client.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/json\r\n"
                        + "Transfer-Encoding: chunked\r\n"
                        + "\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                byte[] chunk = "1\r\n \r\n".getBytes(StandardCharsets.US_ASCII);
                for (int i = 0; i < 500; i++) {
                    out.write(chunk);
                    out.flush();
                    Thread.sleep(40);
                }
            } catch (IOException | InterruptedException expected) {
                disconnected.countDown();
            } finally {
                disconnected.countDown();
            }
        }, "trickling-http-server");
        serverThread.setDaemon(true);
        serverThread.start();
        return serverThread;
    }

    private static void consumeRequestHeaders(Socket client) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            // discard headers
        }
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

    private static String ollamaEmbeddingJson(int dimensions) {
        return "{\"model\":\"nomic-embed-text\",\"embeddings\":[" + jsonVector(dimensions) + "]}";
    }

    private static String openAiEmbeddingJson(int dimensions) {
        return "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":"
                + jsonVector(dimensions)
                + "}],\"model\":\"text-embedding-3-small\",\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}";
    }

    private static String jsonVector(int dimensions) {
        String[] values = new String[dimensions];
        Arrays.fill(values, "0.01");
        return "[" + String.join(",", values) + "]";
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiHttpProperties.class)
    static class AiHttpPropsConfig {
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
}
