package com.documind.ingestion;

import com.documind.common.config.AsyncConfig;
import com.documind.common.web.TraceIdFilter;
import com.documind.document.DocumentReprocessedEvent;
import com.documind.document.DocumentUploadedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Dispatches uploaded, recovered, and commit-verified documents onto the bounded processing executor.
 *
 * <p>Duplicate submissions are intentionally safe: PostgreSQL's conditional {@code CLAIM} in
 * {@link DocumentAttemptRepository} is the single concurrency authority, never in-memory tracking.
 */
@Component
public class DocumentProcessingDispatcher {

    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingDispatcher.class);

    private final ThreadPoolTaskExecutor executor;
    private final DocumentProcessingService processingService;
    private final MeterRegistry meterRegistry;

    public DocumentProcessingDispatcher(
            @Qualifier(AsyncConfig.DOCUMENT_PROCESSING_EXECUTOR) ThreadPoolTaskExecutor executor,
            DocumentProcessingService processingService,
            MeterRegistry meterRegistry) {
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.processingService = Objects.requireNonNull(processingService, "processingService must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDocumentUploaded(DocumentUploadedEvent event) {
        submit(event.documentId(), event.traceId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDocumentReprocessed(DocumentReprocessedEvent event) {
        submit(event.documentId(), event.traceId());
    }

    /**
     * Submits processing work for {@code documentId} with {@code traceId} propagated into the worker thread MDC.
     *
     * @return {@code true} if accepted by the executor; {@code false} if rejected due to queue saturation
     */
    public boolean submit(UUID documentId, String traceId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        String effectiveTraceId = resolveTraceId(traceId);
        String previousTraceId = MDC.get(TraceIdFilter.MDC_KEY);
        MDC.put(TraceIdFilter.MDC_KEY, effectiveTraceId);
        try {
            executor.execute(() -> {
                MDC.put(TraceIdFilter.MDC_KEY, effectiveTraceId);
                try {
                    processingService.processDocument(documentId);
                } catch (LeaseLostException ex) {
                    log.warn("Processing task exited after losing lease for document {} (attempt {})",
                            ex.documentId(), ex.attemptId());
                } catch (RuntimeException ex) {
                    log.error("Unhandled failure in async processing task for document {}", documentId, ex);
                } finally {
                    MDC.clear();
                }
            });
            return true;
        } catch (TaskRejectedException ex) {
            meterRegistry.counter("documind.processing.rejected").increment();
            log.warn("Processing queue full; leaving document {} in UPLOADED status for recovery (traceId={})",
                    documentId, effectiveTraceId);
            return false;
        } finally {
            if (previousTraceId == null) {
                MDC.remove(TraceIdFilter.MDC_KEY);
            } else {
                MDC.put(TraceIdFilter.MDC_KEY, previousTraceId);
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
}
