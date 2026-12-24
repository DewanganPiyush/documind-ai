package com.documind.ingestion;

import com.documind.document.DocumentStatus;
import com.documind.ingestion.DocumentAttemptRepository.ClaimedDocument;
import com.documind.rag.EmbeddingDimensionMismatchException;
import com.documind.rag.EmbeddingService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;

/**
 * Orchestrates the asynchronous PDF ingestion pipeline (docs/architecture.md, §3.1–§3.5):
 * {@code claim → extract → clean & chunk → embed → atomic complete + chunk replace}.
 *
 * <p>Intentionally <b>not</b> annotated with {@code @Transactional}: PDF extraction, text cleaning, chunking,
 * and AI embedding calls execute outside any database transaction. Only the final completion step opens a
 * short transaction, executing the fenced {@code COMPLETE} update first so PostgreSQL acquires the row lock
 * before replacing chunks.
 */
@Service
public class DocumentProcessingService {

    static final String MDC_DOCUMENT_ID = "documentId";
    static final String MDC_ATTEMPT_ID = "attemptId";

    static final String REASON_EMBEDDING_VALIDATION_FAILED =
            "Embedding validation failed. Please retry or contact support.";
    static final String REASON_PROCESSING_TIMEOUT =
            "Document processing exceeded the maximum allowed duration. Please retry.";
    static final String REASON_AI_REQUEST_REJECTED =
            "AI provider rejected the embedding request. Please check provider configuration.";
    static final String REASON_AI_UNAVAILABLE =
            "AI provider unavailable, please retry.";
    static final String REASON_TEMPORARY_INFRASTRUCTURE_ERROR =
            "Temporary system error during document processing. Please retry.";
    static final String REASON_UNEXPECTED_FAILURE =
            "Document processing failed unexpectedly. Please retry.";

    private static final Set<String> TRANSIENT_PROVIDER_EXCEPTIONS = Set.of(
            "com.openai.errors.RateLimitException",
            "com.openai.errors.InternalServerException",
            "com.openai.errors.OpenAIIoException",
            "com.openai.errors.OpenAIRetryableException");

    private static final Set<String> NON_TRANSIENT_PROVIDER_EXCEPTIONS = Set.of(
            "com.openai.errors.BadRequestException",
            "com.openai.errors.UnauthorizedException",
            "com.openai.errors.PermissionDeniedException",
            "com.openai.errors.NotFoundException",
            "com.openai.errors.UnprocessableEntityException");

    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingService.class);

    private final DocumentAttemptRepository attemptRepository;
    private final PdfTextExtractor pdfTextExtractor;
    private final TextChunker textChunker;
    private final EmbeddingService embeddingService;
    private final ChunkRepository chunkRepository;
    private final ProcessingProperties processingProperties;
    private final TransactionTemplate completionTx;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final String workerId;

    @Autowired
    public DocumentProcessingService(DocumentAttemptRepository attemptRepository,
            PdfTextExtractor pdfTextExtractor, TextChunker textChunker, EmbeddingService embeddingService,
            ChunkRepository chunkRepository, ProcessingProperties processingProperties,
            PlatformTransactionManager transactionManager, MeterRegistry meterRegistry) {
        this(attemptRepository, pdfTextExtractor, textChunker, embeddingService, chunkRepository,
                processingProperties, transactionManager, meterRegistry, Clock.systemUTC(), defaultWorkerId());
    }

    DocumentProcessingService(DocumentAttemptRepository attemptRepository,
            PdfTextExtractor pdfTextExtractor, TextChunker textChunker, EmbeddingService embeddingService,
            ChunkRepository chunkRepository, ProcessingProperties processingProperties,
            PlatformTransactionManager transactionManager, MeterRegistry meterRegistry,
            Clock clock, String workerId) {
        this.attemptRepository = Objects.requireNonNull(attemptRepository, "attemptRepository required");
        this.pdfTextExtractor = Objects.requireNonNull(pdfTextExtractor, "pdfTextExtractor required");
        this.textChunker = Objects.requireNonNull(textChunker, "textChunker required");
        this.embeddingService = Objects.requireNonNull(embeddingService, "embeddingService required");
        this.chunkRepository = Objects.requireNonNull(chunkRepository, "chunkRepository required");
        this.processingProperties = Objects.requireNonNull(processingProperties, "processingProperties required");
        this.completionTx = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager required"));
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry required");
        this.clock = Objects.requireNonNull(clock, "clock required");
        this.workerId = Objects.requireNonNull(workerId, "workerId required");
    }

    public void processDocument(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        UUID attemptId = UUID.randomUUID();
        Optional<ClaimedDocument> maybeClaimed = attemptRepository.claim(
                documentId, attemptId, workerId, processingProperties.leaseDuration());
        if (maybeClaimed.isEmpty()) {
            log.debug("Skipping document {} — already claimed or not in UPLOADED status", documentId);
            return;
        }

        ClaimedDocument claimed = maybeClaimed.get();
        meterRegistry.counter("documind.processing.claimed").increment();

        String prevDocId = MDC.get(MDC_DOCUMENT_ID);
        String prevAttemptId = MDC.get(MDC_ATTEMPT_ID);
        MDC.put(MDC_DOCUMENT_ID, documentId.toString());
        MDC.put(MDC_ATTEMPT_ID, attemptId.toString());
        Timer.Sample overallSample = Timer.start(meterRegistry);
        AttemptGuard guard = new AttemptGuard(documentId, attemptId, clock.instant());

        try {
            log.info("Claimed document {} (attempt #{}, worker={})",
                    documentId, claimed.attemptCount(), claimed.workerId());

            ExtractedDocument extracted = timedStage("extract",
                    () -> pdfTextExtractor.extract(claimed.storageKey(), guard::checkAndHeartbeatIfDue));
            guard.checkAndHeartbeatIfDue();

            List<TextChunk> chunks = timedStage("chunk", () -> textChunker.chunk(extracted));
            if (chunks.isEmpty()) {
                throw PdfExtractionException.noExtractableText();
            }
            guard.checkAndHeartbeatIfDue();

            List<String> chunkTexts = chunks.stream().map(TextChunk::content).toList();
            List<float[]> embeddings = timedStage("embed",
                    () -> embeddingService.embedDocuments(chunkTexts, guard::checkAndHeartbeatIfDue));
            if (embeddings.size() != chunks.size()) {
                throw new EmbeddingDimensionMismatchException(
                        "Embedding count (%d) does not match chunk count (%d)."
                                .formatted(embeddings.size(), chunks.size()));
            }
            guard.checkDeadline();

            long activeProfileId = embeddingService.activeProfile().id();
            timedStage("persist", () -> {
                completeAtomically(documentId, attemptId, extracted.pageCount(), chunks, embeddings, activeProfileId);
                return null;
            });

            meterRegistry.counter("documind.processing.completed").increment();
            log.info("Completed processing document {} (pages={}, chunks={}, profileId={})",
                    documentId, extracted.pageCount(), chunks.size(), activeProfileId);
        } catch (LeaseLostException ex) {
            meterRegistry.counter("documind.processing.lease_lost").increment();
            log.warn("Aborting processing for document {} (attempt {}): lease lost", documentId, attemptId);
            throw ex;
        } catch (RuntimeException ex) {
            FailureClassification classification = classify(ex);
            log.warn("Processing failed for document {} (attempt {}, kind={}): {} ({})",
                    documentId, attemptId, classification.kind(), classification.userSafeMessage(),
                    ex.getClass().getSimpleName());
            if (classification.kind() == FailureKind.RETRYABLE) {
                handleRetryableFailureSafely(documentId, attemptId, classification.userSafeMessage());
            } else {
                failAttemptSafely(documentId, attemptId, classification.userSafeMessage());
            }
        } finally {
            overallSample.stop(meterRegistry.timer("documind.processing.duration"));
            restoreMdc(MDC_DOCUMENT_ID, prevDocId);
            restoreMdc(MDC_ATTEMPT_ID, prevAttemptId);
        }
    }

    /**
     * Commits completion and chunk replacement in one transaction.
     *
     * <p>The fenced {@code COMPLETE} update runs first and verifies both {@code processing_attempt_id = ?}
     * and {@code lease_expires_at > now()}, locking the document row before deleting existing chunks or
     * inserting replacement chunks. The schema's approved terminal ready status is {@code COMPLETED}
     * ({@code V1__init_schema.sql}). If the fenced update affects zero rows, {@link LeaseLostException} is
     * thrown and the entire transaction rolls back; any failure during a subsequent JDBC batch likewise rolls
     * back earlier batches, the deletion, and the document status update atomically.
     */
    void completeAtomically(UUID documentId, UUID attemptId, int pageCount, List<TextChunk> chunks,
            List<float[]> embeddings, long activeProfileId) {
        completionTx.executeWithoutResult(status -> {
            boolean won = attemptRepository.complete(
                    documentId, attemptId, pageCount, chunks.size(), activeProfileId);
            if (!won) {
                throw new LeaseLostException(documentId, attemptId);
            }
            chunkRepository.deleteByDocumentId(documentId);
            chunkRepository.saveAll(documentId, chunks, embeddings);
        });
    }

    private void handleRetryableFailureSafely(UUID documentId, UUID attemptId, String safeReason) {
        try {
            Optional<DocumentStatus> outcome = attemptRepository.failOrRequeueForRetry(
                    documentId, attemptId, processingProperties.maxAttempts(), safeReason);
            if (outcome.isEmpty()) {
                meterRegistry.counter("documind.processing.lease_lost").increment();
                log.warn("Retryable failure update skipped for document {} (attempt {}): lease expired or superseded",
                        documentId, attemptId);
            } else if (outcome.get() == DocumentStatus.UPLOADED) {
                meterRegistry.counter("documind.processing.retry_requeued").increment();
                log.info("Re-queued document {} after retryable failure on attempt {}", documentId, attemptId);
            } else {
                meterRegistry.counter("documind.processing.failed").increment();
                log.warn("Document {} exhausted max attempts ({}) after retryable failure on attempt {}",
                        documentId, processingProperties.maxAttempts(), attemptId);
            }
        } catch (RuntimeException dbEx) {
            log.error("Could not record retryable failure state for document {} (attempt {}); recovery will reclaim after lease",
                    documentId, attemptId, dbEx);
        }
    }

    private void failAttemptSafely(UUID documentId, UUID attemptId, String safeReason) {
        try {
            boolean recorded = attemptRepository.fail(documentId, attemptId, safeReason);
            if (recorded) {
                meterRegistry.counter("documind.processing.failed").increment();
            } else {
                meterRegistry.counter("documind.processing.lease_lost").increment();
                log.warn("Failure update skipped for document {} (attempt {}): lease expired or superseded",
                        documentId, attemptId);
            }
        } catch (RuntimeException dbEx) {
            log.error("Could not record failure state for document {} (attempt {}); recovery will reclaim after lease",
                    documentId, attemptId, dbEx);
        }
    }

    private <T> T timedStage(String stage, Supplier<T> action) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            return action.get();
        } finally {
            sample.stop(meterRegistry.timer("documind.processing.stage", "stage", stage));
        }
    }

    static String classifyFailure(RuntimeException ex) {
        return classify(ex).userSafeMessage();
    }

    /**
     * Classifies a processing failure as {@link FailureKind#RETRYABLE} or {@link FailureKind#PERMANENT} and
     * returns a user-safe message suitable for persistence in {@code failure_reason}.
     */
    static FailureClassification classify(RuntimeException ex) {
        if (ex instanceof PdfExtractionException pdfEx) {
            FailureKind kind = pdfEx.reason() == PdfExtractionException.Reason.STORAGE_ERROR
                    ? FailureKind.RETRYABLE
                    : FailureKind.PERMANENT;
            return new FailureClassification(kind, pdfEx.userSafeMessage());
        }
        if (ex instanceof EmbeddingDimensionMismatchException) {
            return new FailureClassification(FailureKind.PERMANENT, REASON_EMBEDDING_VALIDATION_FAILED);
        }
        if (ex instanceof ProcessingTimeoutException) {
            return new FailureClassification(FailureKind.RETRYABLE, REASON_PROCESSING_TIMEOUT);
        }
        if (isCauseOf(ex, NonTransientAiException.class)
                || hasCauseClassName(ex, NON_TRANSIENT_PROVIDER_EXCEPTIONS)) {
            return new FailureClassification(FailureKind.PERMANENT, REASON_AI_REQUEST_REJECTED);
        }
        if (isCauseOf(ex, TransientAiException.class)
                || isCauseOf(ex, ResourceAccessException.class)
                || hasCauseClassName(ex, TRANSIENT_PROVIDER_EXCEPTIONS)) {
            return new FailureClassification(FailureKind.RETRYABLE, REASON_AI_UNAVAILABLE);
        }
        // Check DataAccessResourceFailureException before NonTransientDataAccessException because it is a subclass.
        if (isCauseOf(ex, DataAccessResourceFailureException.class)
                || isCauseOf(ex, TransientDataAccessException.class)) {
            return new FailureClassification(FailureKind.RETRYABLE, REASON_TEMPORARY_INFRASTRUCTURE_ERROR);
        }
        // Check NonTransientDataAccessException before transaction wrappers so wrapped constraint/syntax errors
        // are always treated as permanent.
        if (isCauseOf(ex, NonTransientDataAccessException.class)) {
            return new FailureClassification(FailureKind.PERMANENT, REASON_UNEXPECTED_FAILURE);
        }
        if (isCauseOf(ex, TransactionSystemException.class)
                || isCauseOf(ex, CannotCreateTransactionException.class)) {
            if (hasTransientInfrastructureCause(ex)) {
                return new FailureClassification(FailureKind.RETRYABLE, REASON_TEMPORARY_INFRASTRUCTURE_ERROR);
            }
            return new FailureClassification(FailureKind.PERMANENT, REASON_UNEXPECTED_FAILURE);
        }
        return new FailureClassification(FailureKind.PERMANENT, REASON_UNEXPECTED_FAILURE);
    }

    private static boolean hasTransientInfrastructureCause(Throwable root) {
        Throwable current = root;
        for (int depth = 0; current != null && depth < 16; depth++) {
            if (current instanceof SQLTransientException
                    || current instanceof SQLRecoverableException
                    || current instanceof SQLTimeoutException
                    || current instanceof IOException
                    || current instanceof TimeoutException) {
                return true;
            }
            if (current instanceof SQLException sqlEx && isTransientSqlState(sqlEx.getSQLState())) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    private static boolean isTransientSqlState(String sqlState) {
        if (sqlState == null || sqlState.length() < 2) {
            return false;
        }
        return sqlState.startsWith("08")
                || sqlState.startsWith("40")
                || sqlState.startsWith("53")
                || "57P01".equals(sqlState)
                || "57P02".equals(sqlState)
                || "57P03".equals(sqlState)
                || "57014".equals(sqlState);
    }

    enum FailureKind {
        PERMANENT,
        RETRYABLE
    }

    record FailureClassification(FailureKind kind, String userSafeMessage) {
    }

    private static boolean isCauseOf(Throwable root, Class<? extends Throwable> type) {
        Throwable current = root;
        for (int depth = 0; current != null && depth < 16; depth++) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    private static boolean hasCauseClassName(Throwable root, Set<String> names) {
        Throwable current = root;
        for (int depth = 0; current != null && depth < 16; depth++) {
            if (names.contains(current.getClass().getName())) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    private static void restoreMdc(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }

    private static String defaultWorkerId() {
        String host = "unknown";
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException ignored) {
            // Fall back to runtime name only
        }
        String jvm = ManagementFactory.getRuntimeMXBean().getName();
        String raw = host + ":" + jvm;
        return raw.length() <= DocumentAttemptRepository.MAX_WORKER_ID_LENGTH
                ? raw
                : raw.substring(0, DocumentAttemptRepository.MAX_WORKER_ID_LENGTH);
    }

    private final class AttemptGuard {

        private final UUID documentId;
        private final UUID attemptId;
        private final Instant deadline;
        private Instant lastHeartbeatAt;

        AttemptGuard(UUID documentId, UUID attemptId, Instant startedAt) {
            this.documentId = documentId;
            this.attemptId = attemptId;
            this.deadline = startedAt.plus(processingProperties.maxDuration());
            this.lastHeartbeatAt = startedAt;
        }

        void checkDeadline() {
            if (!clock.instant().isBefore(deadline)) {
                throw new ProcessingTimeoutException();
            }
        }

        void checkAndHeartbeatIfDue() {
            Instant now = clock.instant();
            if (!now.isBefore(deadline)) {
                throw new ProcessingTimeoutException();
            }
            Duration elapsed = Duration.between(lastHeartbeatAt, now);
            if (elapsed.compareTo(processingProperties.heartbeatMinInterval()) < 0) {
                return;
            }
            boolean renewed = attemptRepository.heartbeat(
                    documentId, attemptId, processingProperties.leaseDuration());
            if (!renewed) {
                throw new LeaseLostException(documentId, attemptId);
            }
            lastHeartbeatAt = now;
        }
    }

    static final class ProcessingTimeoutException extends RuntimeException {
        ProcessingTimeoutException() {
            super(REASON_PROCESSING_TIMEOUT);
        }
    }
}
