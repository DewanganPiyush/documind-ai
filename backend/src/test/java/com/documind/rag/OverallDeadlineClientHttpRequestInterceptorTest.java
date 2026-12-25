package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;

class OverallDeadlineClientHttpRequestInterceptorTest {

    private static final HttpRequest DUMMY_REQUEST = new HttpRequest() {
        @Override
        public HttpMethod getMethod() {
            return HttpMethod.GET;
        }

        @Override
        public URI getURI() {
            return URI.create("http://localhost/test");
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }

        @Override
        public java.util.Map<String, Object> getAttributes() {
            return java.util.Map.of();
        }
    };

    @Test
    void constructorValidatesDeadlineAndMaxResponseBytes() {
        assertThatThrownBy(() -> new OverallDeadlineClientHttpRequestInterceptor(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new OverallDeadlineClientHttpRequestInterceptor(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OverallDeadlineClientHttpRequestInterceptor(Duration.ofMillis(-5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OverallDeadlineClientHttpRequestInterceptor(Duration.ofSeconds(1), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void buffersResponseCopiesHeadersClosesStreamAndHandlesNullBody() throws IOException {
        AtomicBoolean streamClosed = new AtomicBoolean(false);
        HttpHeaders sourceHeaders = new HttpHeaders();
        sourceHeaders.add("X-Test", "value");

        try (OverallDeadlineClientHttpRequestInterceptor interceptor =
                new OverallDeadlineClientHttpRequestInterceptor(Duration.ofSeconds(2))) {
            assertThat(interceptor.overallDeadline()).isEqualTo(Duration.ofSeconds(2));

            ClientHttpRequestExecution execution = (req, body) -> stubResponse(
                    HttpStatus.OK, "OK", sourceHeaders, new TrackingStream("hello".getBytes(StandardCharsets.UTF_8), streamClosed));

            try (ClientHttpResponse response = interceptor.intercept(DUMMY_REQUEST, new byte[0], execution)) {
                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(response.getStatusText()).isEqualTo("OK");
                assertThat(response.getHeaders().getFirst("X-Test")).isEqualTo("value");
                assertThat(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
                assertThat(streamClosed.get()).isTrue();
            }

            // Null response body becomes an empty byte array.
            try (ClientHttpResponse response = interceptor.intercept(
                    DUMMY_REQUEST, new byte[0], (req, body) -> stubResponse(HttpStatus.NO_CONTENT, "No Content", new HttpHeaders(), null))) {
                assertThat(response.getBody().readAllBytes()).isEmpty();
            }
        }
    }

    @Test
    void rejectsResponsesExceedingMaxResponseBytesAndClosesStream() {
        AtomicBoolean streamClosed = new AtomicBoolean(false);
        try (OverallDeadlineClientHttpRequestInterceptor interceptor =
                new OverallDeadlineClientHttpRequestInterceptor(Duration.ofSeconds(2), 4)) {
            ClientHttpRequestExecution execution = (req, body) -> stubResponse(
                    HttpStatus.OK, "OK", new HttpHeaders(),
                    new TrackingStream("12345".getBytes(StandardCharsets.UTF_8), streamClosed));

            assertThatThrownBy(() -> interceptor.intercept(DUMMY_REQUEST, new byte[0], execution))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeded maximum allowed size");
            assertThat(streamClosed.get()).isTrue();
        }
    }

    @Test
    void interruptsBlockedExecutionAndClearsCallerInterruptFlagOnTimeout() {
        try (OverallDeadlineClientHttpRequestInterceptor interceptor =
                new OverallDeadlineClientHttpRequestInterceptor(Duration.ofMillis(100))) {
            ClientHttpRequestExecution slowExecution = (req, body) -> {
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException ie) {
                    throw new IOException("interrupted", ie);
                }
                throw new AssertionError("unreachable");
            };

            assertThatThrownBy(() -> interceptor.intercept(DUMMY_REQUEST, new byte[0], slowExecution))
                    .isInstanceOf(HttpTimeoutException.class)
                    .hasMessageContaining("overall deadline");
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void closesBlockingBodyStreamAndThrowsHttpTimeoutExceptionOnDeadline() {
        AtomicBoolean streamClosed = new AtomicBoolean(false);
        CountDownLatch releaseRead = new CountDownLatch(1);
        InputStream blockingBody = new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    releaseRead.await();
                } catch (InterruptedException ie) {
                    throw new IOException("aborted", ie);
                }
                return -1;
            }

            @Override
            public void close() {
                streamClosed.set(true);
                releaseRead.countDown();
            }
        };

        try (OverallDeadlineClientHttpRequestInterceptor interceptor =
                new OverallDeadlineClientHttpRequestInterceptor(Duration.ofMillis(100))) {
            ClientHttpRequestExecution execution = (req, body) ->
                    stubResponse(HttpStatus.OK, "OK", new HttpHeaders(), blockingBody);

            assertThatThrownBy(() -> interceptor.intercept(DUMMY_REQUEST, new byte[0], execution))
                    .isInstanceOf(HttpTimeoutException.class);
            assertThat(streamClosed.get()).isTrue();
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void propagatesNonTimeoutExceptionsAndClosesActiveBodyStream() {
        AtomicBoolean streamClosed = new AtomicBoolean(false);
        InputStream failingBody = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("disk read boom");
            }

            @Override
            public void close() {
                streamClosed.set(true);
            }
        };

        try (OverallDeadlineClientHttpRequestInterceptor interceptor =
                new OverallDeadlineClientHttpRequestInterceptor(Duration.ofSeconds(2))) {
            assertThatThrownBy(() -> interceptor.intercept(
                    DUMMY_REQUEST, new byte[0], (req, body) -> stubResponse(HttpStatus.OK, "OK", new HttpHeaders(), failingBody)))
                    .isInstanceOf(IOException.class)
                    .hasMessage("disk read boom");
            assertThat(streamClosed.get()).isTrue();

            assertThatThrownBy(() -> interceptor.intercept(
                    DUMMY_REQUEST, new byte[0], (req, body) -> {
                        throw new IllegalStateException("unexpected");
                    }))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("unexpected");
        }
    }

    private static ClientHttpResponse stubResponse(HttpStatusCode status, String text, HttpHeaders headers,
            InputStream body) {
        return new ClientHttpResponse() {
            @Override
            public HttpStatusCode getStatusCode() {
                return status;
            }

            @Override
            public String getStatusText() {
                return text;
            }

            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }

            @Override
            public InputStream getBody() {
                return body;
            }

            @Override
            public void close() {
                // Deliberately empty to verify interceptor closes raw stream directly.
            }
        };
    }

    private static final class TrackingStream extends ByteArrayInputStream {
        private final AtomicBoolean closed;

        TrackingStream(byte[] buf, AtomicBoolean closed) {
            super(buf);
            this.closed = closed;
        }

        @Override
        public void close() throws IOException {
            closed.set(true);
            super.close();
        }
    }
}
