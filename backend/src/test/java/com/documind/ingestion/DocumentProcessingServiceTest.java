package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.document.DocumentStatus;
import com.documind.ingestion.DocumentAttemptRepository.ClaimedDocument;
import com.documind.ingestion.DocumentProcessingService.FailureKind;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingDimensionMismatchException;
import com.documind.rag.EmbeddingProfile;
import com.documind.rag.EmbeddingService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.client.ResourceAccessException;

class DocumentProcessingServiceTest {

    private static final UUID DOC_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID USER_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final long PROFILE_ID = 7L;

    private DocumentAttemptRepository attemptRepo;
    private PdfTextExtractor extractor;
    private TextChunker chunker;
    private EmbeddingService embeddingService;
    private ChunkRepository chunkRepo;
    private PlatformTransactionManager txManager;
    private SimpleMeterRegistry meters;
    private MutableClock clock;
    private DocumentProcessingService service;

    @BeforeEach
    void setUp() {
        attemptRepo = mock(DocumentAttemptRepository.class);
        extractor = mock(PdfTextExtractor.class);
        chunker = mock(TextChunker.class);
        embeddingService = mock(EmbeddingService.class);
        chunkRepo = mock(ChunkRepository.class);
        txManager = mock(PlatformTransactionManager.class);
        meters = new SimpleMeterRegistry();
        clock = new MutableClock(Instant.parse("2026-12-24T12:00:00Z"));

        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(embeddingService.activeProfile()).thenReturn(new ActiveEmbeddingProfile(
                new EmbeddingProfile(PROFILE_ID, "ollama", "nomic-embed-text", "sha256:abc",
                        768, "search_document: ", "doc-v1", "search_query: ", "query-v1")));

        ProcessingProperties props = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));

        service = new DocumentProcessingService(attemptRepo, extractor, chunker, embeddingService,
                chunkRepo, props, txManager, meters, clock, "test-worker-1");
    }

    @Test
    void skipsWhenClaimReturnsEmpty() {
        when(attemptRepo.claim(eq(DOC_ID), any(), eq("test-worker-1"), any())).thenReturn(Optional.empty());

        service.processDocument(DOC_ID);

        verifyNoInteractions(extractor, chunker, embeddingService, chunkRepo);
        assertThat(meters.counter("documind.processing.claimed").count()).isZero();
    }

    @Test
    void completesPipelineSendsProgressHeartbeatsAndCleansMdc() {
        ClaimedDocument claimed = claimed();
        when(attemptRepo.claim(eq(DOC_ID), any(), eq("test-worker-1"), any())).thenReturn(Optional.of(claimed));
        when(attemptRepo.heartbeat(eq(DOC_ID), any(), any())).thenReturn(true);
        when(attemptRepo.complete(eq(DOC_ID), any(), eq(25), eq(2), eq(PROFILE_ID))).thenReturn(true);

        AtomicReference<String> seenDocMdc = new AtomicReference<>();
        AtomicReference<String> seenAttemptMdc = new AtomicReference<>();
        when(extractor.extract(eq("files/doc.pdf"), any())).thenAnswer(inv -> {
            seenDocMdc.set(MDC.get(DocumentProcessingService.MDC_DOCUMENT_ID));
            seenAttemptMdc.set(MDC.get(DocumentProcessingService.MDC_ATTEMPT_ID));
            clock.advance(Duration.ofSeconds(20));
            ((Runnable) inv.getArgument(1)).run();
            return new ExtractedDocument(25, java.util.stream.IntStream.rangeClosed(1, 25)
                    .mapToObj(p -> new ExtractedPage(p, "Page " + p))
                    .toList());
        });
        List<TextChunk> chunks = List.of(
                new TextChunk(0, "Hello world", 1, 1, 11),
                new TextChunk(1, "Second chunk", 25, 25, 12));
        when(chunker.chunk(any(ExtractedDocument.class))).thenReturn(chunks);
        when(embeddingService.embedDocuments(anyList(), any())).thenAnswer(inv -> {
            clock.advance(Duration.ofSeconds(20));
            ((Runnable) inv.getArgument(1)).run();
            return List.of(vector(), vector());
        });

        service.processDocument(DOC_ID);

        assertThat(seenDocMdc.get()).isEqualTo(DOC_ID.toString());
        assertThat(seenAttemptMdc.get()).isNotBlank();
        assertThat(MDC.get(DocumentProcessingService.MDC_DOCUMENT_ID)).isNull();
        assertThat(MDC.get(DocumentProcessingService.MDC_ATTEMPT_ID)).isNull();
        verify(chunkRepo).deleteByDocumentId(DOC_ID);
        verify(chunkRepo).saveAll(eq(DOC_ID), eq(chunks), anyList());
        assertThat(meters.counter("documind.processing.completed").count()).isEqualTo(1.0);
    }

    @Test
    void extractionFailureMarksDocumentFailedWithUserSafeMessage() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any())).thenThrow(PdfExtractionException.encrypted(null));
        when(attemptRepo.fail(eq(DOC_ID), any(), eq("Password-protected or extraction-restricted PDFs are not supported.")))
                .thenReturn(true);

        service.processDocument(DOC_ID);

        verify(attemptRepo).fail(eq(DOC_ID), any(),
                eq("Password-protected or extraction-restricted PDFs are not supported."));
        verifyNoInteractions(embeddingService, chunkRepo);
        assertThat(meters.counter("documind.processing.failed").count()).isEqualTo(1.0);
    }

    @Test
    void embeddingTimeoutAndTransientErrorsRequeueForRetryWithSafeAiUnavailableMessage() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any()))
                .thenReturn(new ExtractedDocument(1, List.of(new ExtractedPage(1, "text"))));
        when(chunker.chunk(any())).thenReturn(List.of(new TextChunk(0, "text", 1, 1, 4)));
        when(embeddingService.embedDocuments(anyList(), any()))
                .thenThrow(new ResourceAccessException("timed out", new HttpTimeoutException("PT60S")));
        when(attemptRepo.failOrRequeueForRetry(
                eq(DOC_ID), any(), eq(3), eq(DocumentProcessingService.REASON_AI_UNAVAILABLE)))
                .thenReturn(Optional.of(DocumentStatus.UPLOADED));

        service.processDocument(DOC_ID);

        verify(attemptRepo).failOrRequeueForRetry(
                eq(DOC_ID), any(), eq(3), eq(DocumentProcessingService.REASON_AI_UNAVAILABLE));
        verify(attemptRepo, never()).fail(any(), any(), anyString());
        verify(attemptRepo, never()).complete(any(), any(), anyInt(), anyInt(), anyLong());
        verifyNoInteractions(chunkRepo);
        assertThat(meters.counter("documind.processing.retry_requeued").count()).isEqualTo(1.0);
        assertThat(meters.counter("documind.processing.failed").count()).isZero();
    }

    @Test
    void classifiesPermanentAndRetryableFailuresExplicitly() {
        // Permanent failures
        assertThat(DocumentProcessingService.classify(PdfExtractionException.corruptOrInvalid(null)).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(PdfExtractionException.encrypted(null)).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(PdfExtractionException.noExtractableText()).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(PdfExtractionException.fileMissing(null)).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(PdfExtractionException.tooManyPages(500)).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(new EmbeddingDimensionMismatchException("bad")))
                .satisfies(c -> {
                    assertThat(c.kind()).isEqualTo(FailureKind.PERMANENT);
                    assertThat(c.userSafeMessage())
                            .isEqualTo(DocumentProcessingService.REASON_EMBEDDING_VALIDATION_FAILED);
                });
        assertThat(DocumentProcessingService.classify(new NonTransientAiException("401")))
                .satisfies(c -> {
                    assertThat(c.kind()).isEqualTo(FailureKind.PERMANENT);
                    assertThat(c.userSafeMessage()).isEqualTo(DocumentProcessingService.REASON_AI_REQUEST_REJECTED);
                });
        assertThat(DocumentProcessingService.classify(new DataIntegrityViolationException("constraint")).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(new IllegalStateException("unexpected")).kind())
                .isEqualTo(FailureKind.PERMANENT);

        // Retryable failures
        assertThat(DocumentProcessingService.classify(new TransientAiException("503")))
                .satisfies(c -> {
                    assertThat(c.kind()).isEqualTo(FailureKind.RETRYABLE);
                    assertThat(c.userSafeMessage()).isEqualTo(DocumentProcessingService.REASON_AI_UNAVAILABLE);
                });
        assertThat(DocumentProcessingService.classify(new ResourceAccessException("io")).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(new DataAccessResourceFailureException("db down")))
                .satisfies(c -> {
                    assertThat(c.kind()).isEqualTo(FailureKind.RETRYABLE);
                    assertThat(c.userSafeMessage())
                            .isEqualTo(DocumentProcessingService.REASON_TEMPORARY_INFRASTRUCTURE_ERROR);
                });
        assertThat(DocumentProcessingService.classify(new TransientDataAccessResourceException("deadlock")).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new SQLException("reset", "08006"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new SQLException("deadlock", "40P01"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new CannotCreateTransactionException("open", new SQLException("too many conns", "53300"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new CannotCreateTransactionException("open", new SQLException("admin shutdown", "57P01"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new CannotCreateTransactionException("open", new SQLTransientConnectionException("pool"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new SocketTimeoutException("read timeout"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new CannotCreateTransactionException("open", new TimeoutException("timed out"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new DataAccessResourceFailureException("db down"))).kind())
                .isEqualTo(FailureKind.RETRYABLE);

        // Transaction wrappers with missing or non-transient root causes must be permanent
        assertThat(DocumentProcessingService.classify(new TransactionSystemException("commit failed")).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(new CannotCreateTransactionException("open failed")).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new DataIntegrityViolationException("unique"))).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new SQLException("unique", "23505"))).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(
                new CannotCreateTransactionException("open", new SQLException("auth", "28P01"))).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new SQLException("syntax", "42601"))).kind())
                .isEqualTo(FailureKind.PERMANENT);
        assertThat(DocumentProcessingService.classify(
                new TransactionSystemException("commit", new IllegalStateException("bug"))).kind())
                .isEqualTo(FailureKind.PERMANENT);

        assertThat(DocumentProcessingService.classify(PdfExtractionException.storageError(null)).kind())
                .isEqualTo(FailureKind.RETRYABLE);
        assertThat(DocumentProcessingService.classify(new DocumentProcessingService.ProcessingTimeoutException()))
                .satisfies(c -> {
                    assertThat(c.kind()).isEqualTo(FailureKind.RETRYABLE);
                    assertThat(c.userSafeMessage()).isEqualTo(DocumentProcessingService.REASON_PROCESSING_TIMEOUT);
                });
    }

    @Test
    void retryableFailureTracksExhaustedAndLeaseLostOutcomes() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any())).thenThrow(PdfExtractionException.storageError(null));

        // Exhausted maxAttempts -> FAILED
        when(attemptRepo.failOrRequeueForRetry(eq(DOC_ID), any(), eq(3), anyString()))
                .thenReturn(Optional.of(DocumentStatus.FAILED));
        service.processDocument(DOC_ID);
        assertThat(meters.counter("documind.processing.failed").count()).isEqualTo(1.0);
        assertThat(meters.counter("documind.processing.retry_requeued").count()).isZero();
        assertThat(meters.counter("documind.processing.lease_lost").count()).isZero();

        // Superseded / expired lease -> lease_lost
        when(attemptRepo.failOrRequeueForRetry(eq(DOC_ID), any(), eq(3), anyString()))
                .thenReturn(Optional.empty());
        service.processDocument(DOC_ID);
        assertThat(meters.counter("documind.processing.failed").count()).isEqualTo(1.0);
        assertThat(meters.counter("documind.processing.lease_lost").count()).isEqualTo(1.0);
    }

    @Test
    void permanentFailureCallsFailDirectlyAndNeverRequeues() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any())).thenThrow(PdfExtractionException.corruptOrInvalid(null));
        when(attemptRepo.fail(eq(DOC_ID), any(), anyString())).thenReturn(true);

        service.processDocument(DOC_ID);

        verify(attemptRepo).fail(eq(DOC_ID), any(), anyString());
        verify(attemptRepo, never()).failOrRequeueForRetry(any(), any(), anyInt(), anyString());
    }

    @Test
    void heartbeatFailureThrowsLeaseLostExceptionAndNeverWritesResultsOrFailure() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(attemptRepo.heartbeat(eq(DOC_ID), any(), any())).thenReturn(false);
        when(extractor.extract(anyString(), any())).thenAnswer(inv -> {
            clock.advance(Duration.ofSeconds(20));
            ((Runnable) inv.getArgument(1)).run();
            return new ExtractedDocument(25, List.of(new ExtractedPage(1, "text")));
        });

        assertThatThrownBy(() -> service.processDocument(DOC_ID))
                .isInstanceOf(LeaseLostException.class);

        verify(attemptRepo, never()).complete(any(), any(), anyInt(), anyInt(), anyLong());
        verify(attemptRepo, never()).fail(any(), any(), anyString());
        verify(attemptRepo, never()).failOrRequeueForRetry(any(), any(), anyInt(), anyString());
        verifyNoInteractions(embeddingService, chunkRepo);
        assertThat(meters.counter("documind.processing.lease_lost").count()).isEqualTo(1.0);
    }

    @Test
    void completeReturningFalseThrowsLeaseLostExceptionAndSkipsChunkWrites() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any()))
                .thenReturn(new ExtractedDocument(1, List.of(new ExtractedPage(1, "text"))));
        when(chunker.chunk(any())).thenReturn(List.of(new TextChunk(0, "text", 1, 1, 4)));
        when(embeddingService.embedDocuments(anyList(), any())).thenReturn(List.of(vector()));
        when(attemptRepo.complete(eq(DOC_ID), any(), eq(1), eq(1), eq(PROFILE_ID))).thenReturn(false);

        assertThatThrownBy(() -> service.processDocument(DOC_ID))
                .isInstanceOf(LeaseLostException.class);

        verifyNoInteractions(chunkRepo);
        verify(attemptRepo, never()).fail(any(), any(), anyString());
        verify(attemptRepo, never()).failOrRequeueForRetry(any(), any(), anyInt(), anyString());
        assertThat(meters.counter("documind.processing.lease_lost").count()).isEqualTo(1.0);
    }

    @Test
    void hardMaxDurationExceededRequeuesSafely() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any())).thenAnswer(inv -> {
            clock.advance(Duration.ofMinutes(31));
            return new ExtractedDocument(1, List.of(new ExtractedPage(1, "text")));
        });
        when(attemptRepo.failOrRequeueForRetry(
                eq(DOC_ID), any(), eq(3), eq(DocumentProcessingService.REASON_PROCESSING_TIMEOUT)))
                .thenReturn(Optional.of(DocumentStatus.UPLOADED));

        service.processDocument(DOC_ID);

        verify(attemptRepo).failOrRequeueForRetry(
                eq(DOC_ID), any(), eq(3), eq(DocumentProcessingService.REASON_PROCESSING_TIMEOUT));
        verify(attemptRepo, never()).fail(any(), any(), anyString());
        verifyNoInteractions(chunker, embeddingService, chunkRepo);
        assertThat(meters.counter("documind.processing.retry_requeued").count()).isEqualTo(1.0);
    }

    @Test
    void supersededFailUpdateCountsAsLeaseLostWithoutThrowing() {
        when(attemptRepo.claim(eq(DOC_ID), any(), anyString(), any())).thenReturn(Optional.of(claimed()));
        when(extractor.extract(anyString(), any())).thenThrow(PdfExtractionException.corruptOrInvalid(null));
        when(attemptRepo.fail(eq(DOC_ID), any(), anyString())).thenReturn(false);

        service.processDocument(DOC_ID);

        assertThat(meters.counter("documind.processing.failed").count()).isZero();
        assertThat(meters.counter("documind.processing.lease_lost").count()).isEqualTo(1.0);
    }

    private static ClaimedDocument claimed() {
        return new ClaimedDocument(DOC_ID, USER_ID, "files/doc.pdf", UUID.randomUUID(), 1, "test-worker-1",
                Instant.parse("2026-12-24T12:00:00Z"), Instant.parse("2026-12-24T12:05:00Z"));
    }

    private static float[] vector() {
        float[] v = new float[768];
        Arrays.fill(v, 0.01f);
        return v;
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            this.current = current.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
