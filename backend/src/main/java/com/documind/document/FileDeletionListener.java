package com.documind.document;

import com.documind.common.config.AsyncConfig;
import com.documind.common.web.TraceIdFilter;
import com.documind.document.storage.FileStorageService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Deletes physical PDF files asynchronously <b>after</b> the database delete transaction commits
 * (docs/architecture.md, §3.6).
 *
 * <p>Uses 1 initial attempt plus 3 quick retries (0.5 s, 2 s, 5 s). If every attempt fails or the deletion
 * queue is saturated, the deleted database row is never restored; the file remains an unreachable orphan and
 * is retried on subsequent {@link StorageReconciliationJob} runs.
 */
@Component
public class FileDeletionListener {

    static final List<Duration> DEFAULT_RETRY_DELAYS = List.of(
            Duration.ofMillis(500),
            Duration.ofSeconds(2),
            Duration.ofSeconds(5));

    private static final Logger log = LoggerFactory.getLogger(FileDeletionListener.class);

    private final FileStorageService fileStorage;
    private final Executor executor;
    private final MeterRegistry meterRegistry;
    private final List<Duration> retryDelays;
    private final Sleeper sleeper;

    @Autowired
    public FileDeletionListener(
            FileStorageService fileStorage,
            @Qualifier(AsyncConfig.FILE_DELETION_EXECUTOR) Executor executor,
            MeterRegistry meterRegistry) {
        this(fileStorage, executor, meterRegistry, DEFAULT_RETRY_DELAYS,
                duration -> Thread.sleep(duration.toMillis()));
    }

    FileDeletionListener(
            FileStorageService fileStorage,
            Executor executor,
            MeterRegistry meterRegistry,
            List<Duration> retryDelays,
            Sleeper sleeper) {
        this.fileStorage = Objects.requireNonNull(fileStorage, "fileStorage must not be null");
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        this.retryDelays = List.copyOf(Objects.requireNonNull(retryDelays, "retryDelays must not be null"));
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper must not be null");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDocumentDeleted(DocumentDeletedEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        String effectiveTraceId = resolveTraceId(event.traceId());
        String previousTraceId = MDC.get(TraceIdFilter.MDC_KEY);
        MDC.put(TraceIdFilter.MDC_KEY, effectiveTraceId);
        try {
            executor.execute(() -> {
                MDC.put(TraceIdFilter.MDC_KEY, effectiveTraceId);
                try {
                    deleteWithRetries(event.documentId(), event.storageKey());
                } finally {
                    MDC.clear();
                }
            });
        } catch (TaskRejectedException ex) {
            meterRegistry.counter("documind.storage.orphans.delete_failed").increment();
            log.warn("File deletion queue full for document {} (traceId={}); storage reconciliation will retry",
                    event.documentId(), effectiveTraceId);
        } finally {
            if (previousTraceId == null) {
                MDC.remove(TraceIdFilter.MDC_KEY);
            } else {
                MDC.put(TraceIdFilter.MDC_KEY, previousTraceId);
            }
        }
    }

    private void deleteWithRetries(UUID documentId, String storageKey) {
        int maxRetries = retryDelays.size();
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                boolean deleted = fileStorage.deleteIfExists(storageKey);
                if (deleted) {
                    log.info("Deleted stored file for document {} on attempt {}", documentId, attempt + 1);
                } else {
                    log.debug("Stored file for document {} was already absent on attempt {}", documentId, attempt + 1);
                }
                return;
            } catch (RuntimeException ex) {
                if (attempt >= maxRetries) {
                    meterRegistry.counter("documind.storage.orphans.delete_failed").increment();
                    log.warn("Failed to delete stored file for document {} after {} attempts; "
                            + "storage reconciliation will retry", documentId, maxRetries + 1, ex);
                    return;
                }
                meterRegistry.counter("documind.storage.delete_retries").increment();
                Duration delay = retryDelays.get(attempt);
                log.warn("File deletion attempt {} failed for document {}; retrying in {}",
                        attempt + 1, documentId, delay, ex);
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    meterRegistry.counter("documind.storage.orphans.delete_failed").increment();
                    log.warn("File deletion retries interrupted for document {}; storage reconciliation will retry",
                            documentId);
                    return;
                }
            }
        }
    }

    private static String resolveTraceId(String traceId) {
        if (traceId != null && !traceId.isBlank()) {
            return traceId;
        }
        String current = MDC.get(TraceIdFilter.MDC_KEY);
        if (current != null && !current.isBlank()) {
            return current;
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }
}
