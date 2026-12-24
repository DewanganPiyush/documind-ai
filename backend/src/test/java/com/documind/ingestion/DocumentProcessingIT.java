package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.document.DocumentUploadedEvent;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StagedUpload;
import com.documind.ingestion.DocumentAttemptRepository.ClaimedDocument;
import com.documind.ingestion.ProcessingRecoveryJob.RecoveryReport;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingService;
import com.documind.support.AbstractIntegrationTest;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;

/**
 * End-to-end PostgreSQL 17 + pgvector tests for async processing, conditional claims, leases, heartbeats,
 * fencing (Testing Strategy #13 / #13a), recovery, simulated restart, and atomic multi-batch chunk rollback.
 */
class DocumentProcessingIT extends AbstractIntegrationTest {

    private static Path testStorageRoot;

    @Autowired
    ApplicationContext context;

    @Autowired
    ApplicationEventPublisher eventPublisher;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserRepository users;

    @Autowired
    DocumentRepository documents;

    @Autowired
    FileStorageService fileStorage;

    @Autowired
    DocumentAttemptRepository attemptRepository;

    @Autowired
    DocumentProcessingService processingService;

    @Autowired
    DocumentProcessingDispatcher dispatcher;

    @Autowired
    ProcessingRecoveryJob recoveryJob;

    @Autowired
    ChunkRepository chunkRepository;

    @Autowired
    PdfTextExtractor pdfTextExtractor;

    @Autowired
    TextChunker textChunker;

    @Autowired
    EmbeddingService embeddingService;

    @Autowired
    ProcessingProperties processingProperties;

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    MeterRegistry meterRegistry;

    private User owner;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-processing-it-");
        registry.add("documind.storage.path", () -> testStorageRoot.toString());
    }

    @AfterAll
    static void cleanupStorage() throws IOException {
        if (testStorageRoot != null && Files.exists(testStorageRoot)) {
            try (Stream<Path> paths = Files.walk(testStorageRoot)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // Best-effort cleanup
                    }
                });
            }
        }
    }

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.saveAndFlush(User.newUser(
                "proc-" + suffix + "@example.com",
                "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e",
                "Pipeline Tester",
                Role.USER));
    }

    @AfterEach
    void tearDown() {
        if (owner != null && owner.getId() != null) {
            users.deleteById(owner.getId());
        }
    }

    @Test
    void schedulingIsDisabledInIntegrationTests() {
        assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
    }

    @Test
    void fullPipelineRunsAfterCommitAndPersistsVerifiedChunks() throws Exception {
        Document doc = createStoredDocument(List.of(
                "Page one policy statement about annual leave.",
                "Page two guidelines on expense reimbursement."));
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        // Rolled-back transaction publishing DocumentUploadedEvent must NOT trigger async processing.
        tx.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new DocumentUploadedEvent(doc.getId(), owner.getId(), "trace-rollback"));
            status.setRollbackOnly();
        });
        Thread.sleep(200);
        Document stillUploaded = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(stillUploaded.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(stillUploaded.getProcessingAttemptCount()).isZero();

        // Committed transaction triggers AFTER_COMMIT dispatch -> COMPLETED.
        tx.executeWithoutResult(status ->
                eventPublisher.publishEvent(new DocumentUploadedEvent(doc.getId(), owner.getId(), "trace-commit")));

        Document completed = awaitTerminal(doc.getId());
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(completed.getPageCount()).isEqualTo(2);
        assertThat(completed.getChunkCount()).isGreaterThanOrEqualTo(1);
        assertThat(completed.getEmbeddingProfileId()).isEqualTo(activeProfile.id());
        assertThat(completed.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(completed.getProcessingCompletedAt()).isNotNull();
        assertThat(completed.getLeaseExpiresAt()).isNull();

        List<ChunkRepository.StoredChunk> stored = chunkRepository.findByDocumentIdOrderByChunkIndex(doc.getId());
        assertThat(stored).hasSize(completed.getChunkCount());
        assertThat(stored.getFirst().embeddingDimensions()).isEqualTo(768);
        assertThat(stored.getFirst().pageStart()).isEqualTo(1);
    }

    @Test
    void repeatedSubmissionsResultInSingleAttemptAndNoDuplicateChunks() throws Exception {
        Document doc = createStoredDocument(List.of("Repeated dispatch idempotency check text."));

        for (int i = 0; i < 6; i++) {
            assertThat(dispatcher.submit(doc.getId(), "trace-dup-" + i)).isTrue();
        }

        Document completed = awaitTerminal(doc.getId());
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(completed.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(chunkRepository.countByDocumentId(doc.getId())).isEqualTo(completed.getChunkCount().longValue());
    }

    @Test
    void concurrentClaimsAllowExactlyOneWinner() throws Exception {
        Document doc = createStoredDocument(List.of("Concurrent claim race text."));
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Optional<ClaimedDocument>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String worker = "worker-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return attemptRepository.claim(doc.getId(), UUID.randomUUID(), worker, Duration.ofMinutes(5));
                }));
            }
            ready.await();
            go.countDown();
            for (Future<Optional<ClaimedDocument>> future : futures) {
                if (future.get().isPresent()) {
                    winners.incrementAndGet();
                }
            }
        } finally {
            pool.shutdown();
        }

        assertThat(winners.get()).isEqualTo(1);
        Document row = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(row.getProcessingAttemptCount()).isEqualTo(1);
    }

    @Test
    void heartbeatExtendsActiveLeaseAndExpiredLeaseFencesOutOldWorkerUntilRecovery() throws Exception {
        // Testing Strategy #13a: full deterministic expired-lease lifecycle without sleeping.
        Document doc = createStoredDocument(List.of("Fencing lifecycle test document."));
        UUID attemptA = UUID.randomUUID();
        ClaimedDocument claimA = attemptRepository.claim(
                doc.getId(), attemptA, "worker-a", Duration.ofSeconds(30)).orElseThrow();

        // Active heartbeat extends the lease.
        assertThat(attemptRepository.heartbeat(doc.getId(), attemptA, Duration.ofMinutes(5))).isTrue();
        Document renewed = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(renewed.getLeaseExpiresAt()).isAfter(claimA.leaseExpiresAt());

        // Expire lease in PostgreSQL directly.
        jdbc.update("UPDATE documents SET lease_expires_at = now() - interval '1 second' WHERE id = ?", doc.getId());
        var expiredLease = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow().getLeaseExpiresAt();

        // Worker A cannot renew, complete, or fail once its lease has expired.
        assertThat(attemptRepository.heartbeat(doc.getId(), attemptA, Duration.ofMinutes(5))).isFalse();
        assertThat(documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow().getLeaseExpiresAt())
                .isEqualTo(expiredLease);

        assertThatThrownBy(() -> processingService.completeAtomically(
                doc.getId(), attemptA, 1,
                List.of(new TextChunk(0, "stale", 1, 1, 5)),
                List.of(unitVector(0.2f)),
                activeProfile.id()))
                .isInstanceOf(LeaseLostException.class);
        assertThat(chunkRepository.countByDocumentId(doc.getId())).isZero();

        assertThat(attemptRepository.fail(doc.getId(), attemptA, "stale failure")).isFalse();
        Document stillProcessing = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(stillProcessing.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(stillProcessing.getFailureReason()).isNull();

        // Recovery re-queues and dispatches Worker B, which completes cleanly.
        RecoveryReport report = recoveryJob.recover();
        assertThat(report.requeuedCount()).isGreaterThanOrEqualTo(1);

        Document completed = awaitTerminal(doc.getId());
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(completed.getProcessingAttemptCount()).isEqualTo(2);
        long chunkCount = chunkRepository.countByDocumentId(doc.getId());
        assertThat(chunkCount).isEqualTo(completed.getChunkCount().longValue());

        // Late writes from superseded Worker A still match 0 rows.
        assertThat(attemptRepository.heartbeat(doc.getId(), attemptA, Duration.ofMinutes(5))).isFalse();
        assertThat(attemptRepository.complete(doc.getId(), attemptA, 99, 99, activeProfile.id())).isFalse();
        assertThat(attemptRepository.fail(doc.getId(), attemptA, "late failure")).isFalse();
        assertThat(attemptRepository.failOrRequeueForRetry(
                doc.getId(), attemptA, processingProperties.maxAttempts(), "late retryable")).isEmpty();
        assertThat(documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.COMPLETED);
        assertThat(chunkRepository.countByDocumentId(doc.getId())).isEqualTo(chunkCount);
    }

    @Test
    void recoveryIgnoresLiveLeasesAndMarksExhaustedExpiredAttemptsFailed() {
        Document live = createStoredDocument(List.of("Live lease document."));
        UUID liveAttempt = UUID.randomUUID();
        attemptRepository.claim(live.getId(), liveAttempt, "worker-live", Duration.ofMinutes(5));

        Document exhausted = createStoredDocument(List.of("Exhausted document."));
        attemptRepository.claim(exhausted.getId(), UUID.randomUUID(), "worker-old", Duration.ofSeconds(30));
        jdbc.update("""
                UPDATE documents
                SET    processing_attempt_count = ?, lease_expires_at = now() - interval '2 seconds'
                WHERE  id = ?
                """, processingProperties.maxAttempts(), exhausted.getId());

        recoveryJob.recover();

        Document liveAfter = documents.findByIdAndUserId(live.getId(), owner.getId()).orElseThrow();
        assertThat(liveAfter.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(liveAfter.getProcessingAttemptId()).isEqualTo(liveAttempt);

        Document exhaustedAfter = documents.findByIdAndUserId(exhausted.getId(), owner.getId()).orElseThrow();
        assertThat(exhaustedAfter.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(exhaustedAfter.getFailureReason()).isEqualTo(ProcessingRecoveryJob.EXHAUSTED_FAILURE_REASON);
        assertThat(exhaustedAfter.getProcessingAttemptId()).isNull();
        assertThat(exhaustedAfter.getLeaseExpiresAt()).isNull();
    }

    @Test
    void recoversStaleUploadedDocumentWhileIgnoringFreshUpload() throws Exception {
        Document stale = createStoredDocument(List.of("Never-dispatched stale upload."));
        Document fresh = createStoredDocument(List.of("Fresh upload."));
        jdbc.update("UPDATE documents SET updated_at = now() - interval '10 minutes' WHERE id = ?", stale.getId());

        List<UUID> staleIds = attemptRepository.findStaleUploaded(processingProperties.staleUploadAge(), 100);
        assertThat(staleIds).contains(stale.getId()).doesNotContain(fresh.getId());

        RecoveryReport report = recoveryJob.recover();
        assertThat(report.staleSubmittedCount()).isGreaterThanOrEqualTo(1);

        Document completed = awaitTerminal(stale.getId());
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(documents.findByIdAndUserId(fresh.getId(), owner.getId()).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.UPLOADED);
    }

    @Test
    void simulatedApplicationRestartRecoversExpiredDocumentWithNewWorkerAndNoDuplicateChunks() {
        Document doc = createStoredDocument(List.of("Restart recovery content."));
        // Simulate old JVM claiming the document and crashing before finishing.
        attemptRepository.claim(doc.getId(), UUID.randomUUID(), "old-jvm-worker", Duration.ofSeconds(30));
        jdbc.update("UPDATE documents SET lease_expires_at = now() - interval '5 seconds' WHERE id = ?", doc.getId());

        // Construct brand-new service & recovery instances simulating a fresh JVM startup.
        DocumentProcessingService restartedWorker = new DocumentProcessingService(
                attemptRepository, pdfTextExtractor, textChunker, embeddingService, chunkRepository,
                processingProperties, transactionManager, meterRegistry, Clock.systemUTC(), "restarted-jvm-worker");

        List<DocumentAttemptRepository.RecoveredDocument> recovered = attemptRepository.recoverExpiredLeases(
                processingProperties.maxAttempts(), ProcessingRecoveryJob.EXHAUSTED_FAILURE_REASON);
        assertThat(recovered).extracting(DocumentAttemptRepository.RecoveredDocument::documentId)
                .contains(doc.getId());

        restartedWorker.processDocument(doc.getId());

        Document completed = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(completed.getProcessingAttemptCount()).isEqualTo(2);
        assertThat(completed.getProcessingWorker()).isEqualTo("restarted-jvm-worker");
        assertThat(chunkRepository.countByDocumentId(doc.getId())).isEqualTo(completed.getChunkCount().longValue());
    }

    @Test
    void failureInLaterJdbcBatchRollsBackEntireCompletionAndPreservesExistingChunks() {
        Document doc = createStoredDocument(List.of("Rollback test."));
        UUID attemptId = UUID.randomUUID();
        attemptRepository.claim(doc.getId(), attemptId, "worker-tx", Duration.ofMinutes(5)).orElseThrow();

        // Seed 1 pre-existing chunk that must survive if replacement fails.
        chunkRepository.saveAll(doc.getId(),
                List.of(new TextChunk(0, "Original chunk", 1, 1, "Original chunk".length())),
                List.of(unitVector(0.11f)));

        // Build 205 chunks (> JDBC_BATCH_SIZE = 200) where row #202 duplicates chunk_index=0 in batch #2.
        List<TextChunk> chunks = new ArrayList<>(205);
        List<float[]> embeddings = new ArrayList<>(205);
        for (int i = 0; i < 205; i++) {
            int chunkIndex = (i == 202) ? 0 : i;
            String text = "Batch chunk " + i;
            chunks.add(new TextChunk(chunkIndex, text, 1, 1, text.length()));
            embeddings.add(unitVector(0.2f + i * 0.001f));
        }

        assertThatThrownBy(() -> processingService.completeAtomically(
                doc.getId(), attemptId, 1, chunks, embeddings, activeProfile.id()))
                .isInstanceOf(DataIntegrityViolationException.class);

        Document after = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(after.getEmbeddingProfileId()).isNull();
        assertThat(after.getChunkCount()).isNull();

        List<ChunkRepository.StoredChunk> stored = chunkRepository.findByDocumentIdOrderByChunkIndex(doc.getId());
        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst().content()).isEqualTo("Original chunk");
    }

    @Test
    void recoveryReplacesPreExistingChunksCleanlyWithoutDuplicates() {
        Document doc = createStoredDocument(List.of("Fresh re-indexed content."));
        UUID attemptId = UUID.randomUUID();
        attemptRepository.claim(doc.getId(), attemptId, "worker-replace", Duration.ofMinutes(5)).orElseThrow();

        // Pre-seed two old chunks before atomic completion replaces them.
        chunkRepository.saveAll(doc.getId(),
                List.of(
                        new TextChunk(0, "Old chunk zero", 1, 1, "Old chunk zero".length()),
                        new TextChunk(1, "Old chunk one", 1, 1, "Old chunk one".length())),
                List.of(unitVector(0.1f), unitVector(0.2f)));

        processingService.completeAtomically(
                doc.getId(), attemptId, 1,
                List.of(new TextChunk(0, "Replacement chunk", 1, 1, "Replacement chunk".length())),
                List.of(unitVector(0.3f)),
                activeProfile.id());

        List<ChunkRepository.StoredChunk> stored = chunkRepository.findByDocumentIdOrderByChunkIndex(doc.getId());
        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst().content()).isEqualTo("Replacement chunk");
    }

    @Test
    void expiredWorkerCannotDeleteOrReplaceChunksProducedByNewerAttempt() {
        // Case 1: Newer attempt has COMPLETED with 2 distinct chunks.
        Document doc = createStoredDocument(List.of("Ownership fencing document."));
        UUID attemptA = UUID.randomUUID();
        attemptRepository.claim(doc.getId(), attemptA, "worker-a", Duration.ofSeconds(30)).orElseThrow();
        jdbc.update("UPDATE documents SET lease_expires_at = now() - interval '1 second' WHERE id = ?", doc.getId());

        // Deterministically recover without racing the async executor.
        List<DocumentAttemptRepository.RecoveredDocument> recovered = attemptRepository.recoverExpiredLeases(
                processingProperties.maxAttempts(), ProcessingRecoveryJob.EXHAUSTED_FAILURE_REASON);
        assertThat(recovered).extracting(DocumentAttemptRepository.RecoveredDocument::documentId)
                .contains(doc.getId());

        UUID attemptB = UUID.randomUUID();
        attemptRepository.claim(doc.getId(), attemptB, "worker-b", Duration.ofMinutes(5)).orElseThrow();
        processingService.completeAtomically(
                doc.getId(), attemptB, 1,
                List.of(
                        new TextChunk(0, "Worker B chunk 0", 1, 1, "Worker B chunk 0".length()),
                        new TextChunk(1, "Worker B chunk 1", 1, 1, "Worker B chunk 1".length())),
                List.of(unitVector(0.4f), unitVector(0.5f)),
                activeProfile.id());

        // Stale Worker A attempts to delete/replace Worker B's chunks.
        assertThatThrownBy(() -> processingService.completeAtomically(
                doc.getId(), attemptA, 1,
                List.of(new TextChunk(0, "Stale Worker A chunk", 1, 1, "Stale Worker A chunk".length())),
                List.of(unitVector(0.9f)),
                activeProfile.id()))
                .isInstanceOf(LeaseLostException.class);

        Document afterCompleted = documents.findByIdAndUserId(doc.getId(), owner.getId()).orElseThrow();
        assertThat(afterCompleted.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(afterCompleted.getProcessingAttemptId()).isEqualTo(attemptB);
        List<ChunkRepository.StoredChunk> storedCompleted =
                chunkRepository.findByDocumentIdOrderByChunkIndex(doc.getId());
        assertThat(storedCompleted).extracting(ChunkRepository.StoredChunk::content)
                .containsExactly("Worker B chunk 0", "Worker B chunk 1");

        // Case 2: Newer attempt C is actively PROCESSING and already holds chunks.
        Document activeDoc = createStoredDocument(List.of("Active worker fencing document."));
        UUID staleAttempt = UUID.randomUUID();
        UUID attemptC = UUID.randomUUID();
        attemptRepository.claim(activeDoc.getId(), attemptC, "worker-c", Duration.ofMinutes(5)).orElseThrow();
        chunkRepository.saveAll(activeDoc.getId(),
                List.of(new TextChunk(0, "Worker C active chunk", 1, 1, "Worker C active chunk".length())),
                List.of(unitVector(0.6f)));

        assertThat(attemptRepository.heartbeat(activeDoc.getId(), staleAttempt, Duration.ofMinutes(5))).isFalse();
        assertThat(attemptRepository.fail(activeDoc.getId(), staleAttempt, "superseded failure")).isFalse();
        assertThat(attemptRepository.failOrRequeueForRetry(
                activeDoc.getId(), staleAttempt, processingProperties.maxAttempts(), "superseded retryable"))
                .isEmpty();
        assertThatThrownBy(() -> processingService.completeAtomically(
                activeDoc.getId(), staleAttempt, 1,
                List.of(new TextChunk(0, "Superseded chunk", 1, 1, "Superseded chunk".length())),
                List.of(unitVector(0.8f)),
                activeProfile.id()))
                .isInstanceOf(LeaseLostException.class);

        Document afterActive = documents.findByIdAndUserId(activeDoc.getId(), owner.getId()).orElseThrow();
        assertThat(afterActive.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(afterActive.getProcessingAttemptId()).isEqualTo(attemptC);
        List<ChunkRepository.StoredChunk> storedActive =
                chunkRepository.findByDocumentIdOrderByChunkIndex(activeDoc.getId());
        assertThat(storedActive).extracting(ChunkRepository.StoredChunk::content)
                .containsExactly("Worker C active chunk");
    }

    @Test
    void permanentFailuresMarkFailedImmediatelyWithoutRequeue() throws Exception {
        Document corrupt = createRawStoredDocument(
                "%PDF-1.7\ncorrupted body without xref or trailer\n".getBytes(StandardCharsets.UTF_8));
        processingService.processDocument(corrupt.getId());
        Document corruptAfter = documents.findByIdAndUserId(corrupt.getId(), owner.getId()).orElseThrow();
        assertThat(corruptAfter.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(corruptAfter.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(corruptAfter.getLeaseExpiresAt()).isNull();
        assertThat(corruptAfter.getFailureReason())
                .isEqualTo("The uploaded PDF file could not be read or appears corrupted.");
        assertThat(chunkRepository.countByDocumentId(corrupt.getId())).isZero();

        Document encrypted = createRawStoredDocument(buildEncryptedPdf("Restricted text", "owner-pw", "user-pw"));
        processingService.processDocument(encrypted.getId());
        Document encryptedAfter = documents.findByIdAndUserId(encrypted.getId(), owner.getId()).orElseThrow();
        assertThat(encryptedAfter.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(encryptedAfter.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(encryptedAfter.getLeaseExpiresAt()).isNull();
        assertThat(encryptedAfter.getFailureReason())
                .isEqualTo("Password-protected or extraction-restricted PDFs are not supported.");
        assertThat(chunkRepository.countByDocumentId(encrypted.getId())).isZero();

        Document blank = createRawStoredDocument(buildBlankPdf());
        processingService.processDocument(blank.getId());
        Document blankAfter = documents.findByIdAndUserId(blank.getId(), owner.getId()).orElseThrow();
        assertThat(blankAfter.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(blankAfter.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(blankAfter.getLeaseExpiresAt()).isNull();
        assertThat(blankAfter.getFailureReason()).contains("No extractable text");
        assertThat(chunkRepository.countByDocumentId(blank.getId())).isZero();
    }

    @Test
    void retryableFailuresRequeueUpToMaxAttemptsThenFailAndSucceedWithoutDuplicateChunks() {
        assertThat(processingProperties.maxAttempts()).isEqualTo(3);
        EmbeddingService failingEmbeddings = mock(EmbeddingService.class);
        when(failingEmbeddings.activeProfile()).thenReturn(activeProfile);
        when(failingEmbeddings.embedDocuments(anyList(), any()))
                .thenThrow(new ResourceAccessException("provider temporarily down"));

        DocumentProcessingService failingService = new DocumentProcessingService(
                attemptRepository, pdfTextExtractor, textChunker, failingEmbeddings, chunkRepository,
                processingProperties, transactionManager, meterRegistry, Clock.systemUTC(), "retry-worker");

        // Exhaustion across maxAttempts (3)
        Document exhaustedDoc = createStoredDocument(List.of("Transient failure exhaustion test."));
        failingService.processDocument(exhaustedDoc.getId());
        Document after1 = documents.findByIdAndUserId(exhaustedDoc.getId(), owner.getId()).orElseThrow();
        assertThat(after1.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(after1.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(after1.getFailureReason()).isNull();
        assertThat(after1.getProcessingAttemptId()).isNull();
        assertThat(after1.getLeaseExpiresAt()).isNull();
        assertThat(chunkRepository.countByDocumentId(exhaustedDoc.getId())).isZero();

        failingService.processDocument(exhaustedDoc.getId());
        Document after2 = documents.findByIdAndUserId(exhaustedDoc.getId(), owner.getId()).orElseThrow();
        assertThat(after2.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(after2.getProcessingAttemptCount()).isEqualTo(2);
        assertThat(after2.getFailureReason()).isNull();
        assertThat(after2.getProcessingAttemptId()).isNull();
        assertThat(after2.getLeaseExpiresAt()).isNull();
        assertThat(chunkRepository.countByDocumentId(exhaustedDoc.getId())).isZero();

        failingService.processDocument(exhaustedDoc.getId());
        Document after3 = documents.findByIdAndUserId(exhaustedDoc.getId(), owner.getId()).orElseThrow();
        assertThat(after3.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(after3.getProcessingAttemptCount()).isEqualTo(processingProperties.maxAttempts());
        assertThat(after3.getFailureReason()).isEqualTo(DocumentProcessingService.REASON_AI_UNAVAILABLE);
        assertThat(after3.getLeaseExpiresAt()).isNull();
        assertThat(chunkRepository.countByDocumentId(exhaustedDoc.getId())).isZero();

        // Recovery success on attempt 2 without duplicate chunk records
        Document recoveringDoc = createStoredDocument(List.of("Recovering document content for retry test."));
        failingService.processDocument(recoveringDoc.getId());
        Document requeued = documents.findByIdAndUserId(recoveringDoc.getId(), owner.getId()).orElseThrow();
        assertThat(requeued.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(requeued.getProcessingAttemptCount()).isEqualTo(1);

        processingService.processDocument(recoveringDoc.getId());
        Document completed = documents.findByIdAndUserId(recoveringDoc.getId(), owner.getId()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(completed.getProcessingAttemptCount()).isEqualTo(2);
        List<ChunkRepository.StoredChunk> stored =
                chunkRepository.findByDocumentIdOrderByChunkIndex(recoveringDoc.getId());
        assertThat(stored).hasSize(completed.getChunkCount());
        assertThat(stored.stream().map(ChunkRepository.StoredChunk::chunkIndex).distinct().count())
                .isEqualTo(stored.size());

        // Fencing: expired lease cannot call failOrRequeueForRetry
        Document fencedDoc = createStoredDocument(List.of("Fenced retryable failure test."));
        UUID expiredAttempt = UUID.randomUUID();
        attemptRepository.claim(fencedDoc.getId(), expiredAttempt, "worker-exp", Duration.ofSeconds(30)).orElseThrow();
        jdbc.update("UPDATE documents SET lease_expires_at = now() - interval '1 second' WHERE id = ?",
                fencedDoc.getId());

        Optional<DocumentStatus> fencedOutcome = attemptRepository.failOrRequeueForRetry(
                fencedDoc.getId(), expiredAttempt, processingProperties.maxAttempts(), "stale retryable");
        assertThat(fencedOutcome).isEmpty();
        Document stillProcessing = documents.findByIdAndUserId(fencedDoc.getId(), owner.getId()).orElseThrow();
        assertThat(stillProcessing.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(stillProcessing.getFailureReason()).isNull();
    }

    private Document createStoredDocument(List<String> pages) {
        try {
            return createRawStoredDocument(buildPdf(pages));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private Document createRawStoredDocument(byte[] bytes) {
        StagedUpload staged = fileStorage.stagePdf(new ByteArrayInputStream(bytes), 20L * 1024 * 1024);
        String storageKey = fileStorage.promote(staged);
        return documents.saveAndFlush(Document.newUploaded(
                owner.getId(), "sample.pdf", storageKey, "application/pdf",
                staged.sizeBytes(), staged.sha256Hex()));
    }

    private Document awaitTerminal(UUID docId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        Document latest = null;
        while (System.nanoTime() < deadline) {
            latest = documents.findByIdAndUserId(docId, owner.getId()).orElseThrow();
            if (latest.getStatus() == DocumentStatus.COMPLETED || latest.getStatus() == DocumentStatus.FAILED) {
                return latest;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Document " + docId + " did not reach terminal state; last=" + latest);
    }

    private static byte[] buildPdf(List<String> pageTexts) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(font, 12);
                    content.newLineAtOffset(50, 700);
                    content.showText(text);
                    content.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] buildBlankPdf() throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] buildEncryptedPdf(String text, String ownerPassword, String userPassword)
            throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(font, 12);
                content.newLineAtOffset(50, 700);
                content.showText(text);
                content.endText();
            }
            doc.protect(new StandardProtectionPolicy(ownerPassword, userPassword, new AccessPermission()));
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static float[] unitVector(float first) {
        float[] vector = new float[768];
        Arrays.fill(vector, 0.001f);
        vector[0] = first;
        double sumSq = 0;
        for (float v : vector) {
            sumSq += (double) v * v;
        }
        float scale = (float) (1.0 / Math.sqrt(sumSq));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
        return vector;
    }
}
