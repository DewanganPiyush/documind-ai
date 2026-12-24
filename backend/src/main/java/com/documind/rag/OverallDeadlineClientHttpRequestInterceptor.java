package com.documind.rag;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Enforces a genuine wall-clock deadline covering connection setup, response headers, and reading the entire
 * response body on imperative {@code RestClient} calls.
 *
 * <p>Neither Reactor Netty's {@code responseTimeout} nor JDK {@code HttpClient}'s read timeout alone stops a
 * server that trickles a few bytes every second. This interceptor schedules a single deadline timer, closes the
 * raw body {@link InputStream} directly on expiry (never calling {@link ClientHttpResponse#close()}, because
 * both {@code JdkClientHttpResponse} and {@code ReactorClientHttpResponse} call {@code StreamUtils.drain} in
 * {@code close()}), interrupts the executing thread to cancel in-flight header/connect waits, buffers bounded
 * responses, and always throws {@link HttpTimeoutException} on expiry so {@code DefaultRestClient} wraps it into
 * a retryable {@code ResourceAccessException}.
 */
public final class OverallDeadlineClientHttpRequestInterceptor implements ClientHttpRequestInterceptor, AutoCloseable {

    public static final int DEFAULT_MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    private static final int READ_BUFFER_BYTES = 8 * 1024;

    private final Duration overallDeadline;
    private final long overallDeadlineNanos;
    private final int maxResponseBytes;
    private final ScheduledThreadPoolExecutor scheduler;

    public OverallDeadlineClientHttpRequestInterceptor(Duration overallDeadline) {
        this(overallDeadline, DEFAULT_MAX_RESPONSE_BYTES);
    }

    public OverallDeadlineClientHttpRequestInterceptor(Duration overallDeadline, int maxResponseBytes) {
        Objects.requireNonNull(overallDeadline, "overallDeadline must not be null");
        if (overallDeadline.isZero() || overallDeadline.isNegative()) {
            throw new IllegalArgumentException("overallDeadline must be strictly positive");
        }
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be strictly positive");
        }
        this.overallDeadline = overallDeadline;
        this.overallDeadlineNanos = overallDeadline.toNanos();
        this.maxResponseBytes = maxResponseBytes;
        this.scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "documind-http-deadline");
            thread.setDaemon(true);
            return thread;
        });
        this.scheduler.setRemoveOnCancelPolicy(true);
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        Thread callerThread = Thread.currentThread();
        Object interruptLock = new Object();
        boolean[] callerExited = { false };
        AtomicBoolean completed = new AtomicBoolean(false);
        AtomicBoolean timedOut = new AtomicBoolean(false);
        AtomicReference<InputStream> activeBodyStream = new AtomicReference<>();

        ScheduledFuture<?> timeoutTask = scheduler.schedule(() -> {
            synchronized (interruptLock) {
                if (!completed.compareAndSet(false, true)) {
                    return;
                }
                timedOut.set(true);
                if (!callerExited[0]) {
                    callerThread.interrupt();
                }
            }
            closeQuietly(activeBodyStream.getAndSet(null));
        }, overallDeadlineNanos, TimeUnit.NANOSECONDS);

        try {
            ClientHttpResponse raw = execution.execute(request, body);
            HttpStatusCode statusCode = raw.getStatusCode();
            String statusText = raw.getStatusText();
            HttpHeaders headers = HttpHeaders.readOnlyHttpHeaders(copyHeaders(raw.getHeaders()));

            if (timedOut.get()) {
                throw timeoutException(null);
            }

            InputStream rawBody = raw.getBody();
            byte[] responseBytes = readBounded(rawBody, activeBodyStream, timedOut);

            if (!completed.compareAndSet(false, true)) {
                throw timeoutException(null);
            }
            return new BufferedClientHttpResponse(statusCode, statusText, headers, responseBytes);
        } catch (IOException | RuntimeException e) {
            closeQuietly(activeBodyStream.getAndSet(null));
            if (timedOut.get()) {
                throw timeoutException(e);
            }
            throw e;
        } finally {
            timeoutTask.cancel(false);
            synchronized (interruptLock) {
                callerExited[0] = true;
                completed.set(true);
                if (timedOut.get()) {
                    // Clear only the interrupt raised by our own deadline timer.
                    Thread.interrupted();
                }
            }
        }
    }

    private byte[] readBounded(InputStream rawBody, AtomicReference<InputStream> activeBodyStream,
            AtomicBoolean timedOut) throws IOException {
        if (rawBody == null) {
            return new byte[0];
        }
        activeBodyStream.set(rawBody);
        if (timedOut.get()) {
            closeQuietly(activeBodyStream.getAndSet(null));
            throw timeoutException(null);
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[READ_BUFFER_BYTES];
        long totalBytes = 0;
        boolean reachedEof = false;
        try {
            while (true) {
                if (timedOut.get()) {
                    throw timeoutException(null);
                }
                int read = rawBody.read(buffer);
                if (timedOut.get()) {
                    throw timeoutException(null);
                }
                if (read == -1) {
                    reachedEof = true;
                    break;
                }
                totalBytes += read;
                if (totalBytes > maxResponseBytes) {
                    throw new IOException("HTTP response exceeded maximum allowed size of "
                            + maxResponseBytes + " bytes");
                }
                output.write(buffer, 0, read);
            }
        } finally {
            InputStream stream = activeBodyStream.getAndSet(null);
            if (stream != null) {
                if (reachedEof && !timedOut.get()) {
                    // Clean EOF close lets JDK HttpClient cancel its per-request timeout future and reuse sockets.
                    stream.close();
                } else {
                    closeQuietly(stream);
                }
            }
        }
        return output.toByteArray();
    }

    private HttpTimeoutException timeoutException(Throwable cause) {
        HttpTimeoutException timeout = new HttpTimeoutException(
                "HTTP request exceeded overall deadline of " + overallDeadline);
        if (cause != null) {
            timeout.initCause(cause);
        }
        return timeout;
    }

    private static HttpHeaders copyHeaders(HttpHeaders source) {
        HttpHeaders copy = new HttpHeaders();
        source.forEach(copy::addAll);
        return copy;
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException | RuntimeException ignored) {
            // Best-effort abort while handling timeout or read failure.
        }
    }

    public Duration overallDeadline() {
        return overallDeadline;
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }

    private static final class BufferedClientHttpResponse implements ClientHttpResponse {

        private final HttpStatusCode statusCode;
        private final String statusText;
        private final HttpHeaders headers;
        private final byte[] body;

        BufferedClientHttpResponse(HttpStatusCode statusCode, String statusText, HttpHeaders headers, byte[] body) {
            this.statusCode = statusCode;
            this.statusText = statusText;
            this.headers = headers;
            this.body = body;
        }

        @Override
        public HttpStatusCode getStatusCode() {
            return statusCode;
        }

        @Override
        public String getStatusText() {
            return statusText;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(body);
        }

        @Override
        public void close() {
            // Response body is already buffered and the underlying stream was already closed.
        }
    }
}
