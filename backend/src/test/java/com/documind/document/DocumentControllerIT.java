package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.document.dto.DocumentStatusResponse;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StagedUpload;
import com.documind.ingestion.ChunkRepository;
import com.documind.ingestion.DocumentAttemptRepository;
import com.documind.ingestion.DocumentProcessingDispatcher;
import com.documind.ingestion.DocumentProcessingService;
import com.documind.ingestion.LeaseLostException;
import com.documind.ingestion.ProcessingProperties;
import com.documind.ingestion.ProcessingRecoveryJob;
import com.documind.ingestion.TextChunk;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingProfile;
import com.documind.rag.EmbeddingProfileRepository;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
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
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end PostgreSQL 17 + pgvector tests for document listing, details, status, reprocessing, deletion,
 * ownership isolation, post-commit file cleanup, and stale-worker fencing after delete.
 */
@AutoConfigureMockMvc
class DocumentControllerIT extends AbstractIntegrationTest {

    private static Path testStorageRoot;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    ApplicationEventPublisher eventPublisher;

    @Autowired
    DocumentRepository documents;

    @Autowired
    DocumentAttemptRepository attemptRepository;

    @Autowired
    DocumentService documentService;

    @Autowired
    DocumentProcessingService processingService;

    @Autowired
    ProcessingRecoveryJob recoveryJob;

    @Autowired
    ProcessingProperties processingProperties;

    @Autowired
    ChunkRepository chunkRepository;

    @Autowired
    FileStorageService fileStorage;

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    EmbeddingProfileRepository profileRepository;

    @Autowired
    MeterRegistry meterRegistry;

    private TestUsers testUsers;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) throws IOException {
        testStorageRoot = Files.createTempDirectory("documind-doc-controller-it-");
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
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    @Test
    void listsEmptyAndPagedDocumentsWithStatusFilterSortingAndOwnershipIsolation() throws Exception {
        LoggedInUser userA = testUsers.registerAndLogin();
        LoggedInUser userB = testUsers.registerAndLogin();

        // Empty list
        mvc.perform(get("/api/v1/documents").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0))
                .andExpect(jsonPath("$.last").value(true));

        Document d1 = createStoredDocument(UUID.fromString(userA.id()), "alpha.pdf", List.of("Alpha content."));
        Document d2 = createStoredDocument(UUID.fromString(userA.id()), "beta.pdf", List.of("Beta content."));
        Document d3 = createStoredDocument(UUID.fromString(userA.id()), "gamma.pdf", List.of("Gamma content."));
        Document otherUserDoc = createStoredDocument(UUID.fromString(userB.id()), "secret.pdf", List.of("Secret B."));

        // Set deterministic timestamps and statuses for filtering/tie-breaker checks.
        jdbc.update("""
                UPDATE documents
                SET    status = 'COMPLETED', embedding_profile_id = ?, page_count = 1, chunk_count = 1,
                       created_at = timestamptz '2026-12-24T10:00:00Z',
                       updated_at = timestamptz '2026-12-24T11:00:00Z',
                       size_bytes = 200
                WHERE  id IN (?, ?)
                """, activeProfile.id(), d1.getId(), d2.getId());
        jdbc.update("""
                UPDATE documents
                SET    status = 'FAILED', failure_reason = 'Corrupt PDF',
                       created_at = timestamptz '2026-12-24T09:00:00Z',
                       updated_at = timestamptz '2026-12-24T12:00:00Z',
                       size_bytes = 300
                WHERE  id = ?
                """, d3.getId());

        // Pagination
        mvc.perform(get("/api/v1/documents?page=0&size=2").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.last").value(false));

        MvcResult page1 = mvc.perform(get("/api/v1/documents?page=1&size=2").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.last").value(true))
                .andReturn();
        assertThat(page1.getResponse().getContentAsString()).doesNotContain(otherUserDoc.getId().toString());

        // Deterministic ID tie-breaker when createdAt values are equal (PostgreSQL compares UUIDs unsigned)
        String id1 = d1.getId().toString();
        String id2 = d2.getId().toString();
        String tieFirst = id1.compareTo(id2) < 0 ? id1 : id2;
        String tieSecond = id1.compareTo(id2) < 0 ? id2 : id1;
        mvc.perform(get("/api/v1/documents?status=COMPLETED&sort=createdAt,desc")
                        .header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].id").value(tieFirst))
                .andExpect(jsonPath("$.content[1].id").value(tieSecond));

        // Status filter FAILED
        mvc.perform(get("/api/v1/documents?status=FAILED").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(d3.getId().toString()));

        // Filename, size, updatedAt, status sorts all work
        mvc.perform(get("/api/v1/documents?sort=originalFilename,asc").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].originalFilename").value("alpha.pdf"));
        mvc.perform(get("/api/v1/documents?sort=sizeBytes,desc").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(d3.getId().toString()));
        mvc.perform(get("/api/v1/documents?sort=updatedAt,desc").header("Authorization", userA.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(d3.getId().toString()));
        mvc.perform(get("/api/v1/documents?sort=status,desc").header("Authorization", userA.bearer()))
                .andExpect(status().isOk());

        // User B only sees User B's document
        mvc.perform(get("/api/v1/documents").header("Authorization", userB.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(otherUserDoc.getId().toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "page=-1",
            "page=abc",
            "size=0",
            "size=101",
            "status=UNKNOWN",
            "sort=storageKey,asc",
            "sort=createdAt,sideways"
    })
    void invalidListParametersReturn400ValidationFailed(String query) throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        mvc.perform(get("/api/v1/documents?" + query).header("Authorization", user.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1));
    }

    @Test
    void returnsDetailsStatusReindexFlagAndConsistent404AcrossUsers() throws Exception {
        LoggedInUser owner = testUsers.registerAndLogin();
        LoggedInUser other = testUsers.registerAndLogin();

        Document doc = createStoredDocument(UUID.fromString(owner.id()), "handbook.pdf", List.of("Handbook details text."));
        processingService.processDocument(doc.getId());

        MvcResult detailResult = mvc.perform(get("/api/v1/documents/" + doc.getId())
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(doc.getId().toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.embeddingModel").value(activeProfile.profile().label()))
                .andExpect(jsonPath("$.reindexRequired").value(false))
                .andExpect(jsonPath("$.processingAttempts").value(1))
                .andReturn();
        assertThat(detailResult.getResponse().getContentAsString())
                .doesNotContain("storageKey", doc.getStorageKey(), testStorageRoot.toString());

        mvc.perform(get("/api/v1/documents/" + doc.getId() + "/status")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(doc.getId().toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.failureReason").doesNotExist());

        // Link to an older embedding profile -> reindexRequired becomes true.
        EmbeddingProfile oldProfile = profileRepository.findOrCreate(new EmbeddingProfile(
                null, "openai", "legacy-embed-" + UUID.randomUUID(), null,
                768, null, "doc-v1", null, "query-v1"));
        jdbc.update("UPDATE documents SET embedding_profile_id = ? WHERE id = ?", oldProfile.id(), doc.getId());

        mvc.perform(get("/api/v1/documents/" + doc.getId()).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingModel").value(oldProfile.label()))
                .andExpect(jsonPath("$.reindexRequired").value(true));

        // Missing UUID and other user's UUID return identical 404 NOT_FOUND.
        UUID missingId = UUID.randomUUID();
        JsonNode otherBody = jsonMapper.readTree(mvc.perform(get("/api/v1/documents/" + doc.getId())
                        .header("Authorization", other.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andReturn().getResponse().getContentAsString());
        JsonNode missingBody = jsonMapper.readTree(mvc.perform(get("/api/v1/documents/" + missingId)
                        .header("Authorization", other.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andReturn().getResponse().getContentAsString());
        assertThat(otherBody.get("detail").asString()).isEqualTo(missingBody.get("detail").asString());

        mvc.perform(get("/api/v1/documents/" + doc.getId() + "/status")
                        .header("Authorization", other.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    @Test
    void reprocessesFailedAndReindexRequiredDocumentsAndEnforcesStateAndOwnershipRules() throws Exception {
        LoggedInUser owner = testUsers.registerAndLogin();
        LoggedInUser other = testUsers.registerAndLogin();

        // FAILED document -> 202, resets metadata, completes asynchronously after commit
        Document failedDoc = createStoredDocument(UUID.fromString(owner.id()), "retry.pdf", List.of("Retry document content."));
        jdbc.update("""
                UPDATE documents
                SET    status = 'FAILED', processing_attempt_count = 3, failure_reason = 'Previous failure'
                WHERE  id = ?
                """, failedDoc.getId());

        mvc.perform(post("/api/v1/documents/" + failedDoc.getId() + "/reprocess")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(failedDoc.getId().toString()))
                .andExpect(jsonPath("$.status").value("UPLOADED"))
                .andExpect(jsonPath("$.failureReason").doesNotExist());

        Document completed = awaitStatus(failedDoc.getId(), UUID.fromString(owner.id()), DocumentStatus.COMPLETED);
        assertThat(completed.getProcessingAttemptCount()).isEqualTo(1);
        assertThat(completed.getFailureReason()).isNull();
        assertThat(completed.getEmbeddingProfileId()).isEqualTo(activeProfile.id());

        // COMPLETED with active profile -> 409 INVALID_DOCUMENT_STATE
        mvc.perform(post("/api/v1/documents/" + failedDoc.getId() + "/reprocess")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DOCUMENT_STATE"));

        // COMPLETED with old profile (reindexRequired=true) -> 202, replaces chunks cleanly
        EmbeddingProfile oldProfile = profileRepository.findOrCreate(new EmbeddingProfile(
                null, "openai", "legacy-reproc-" + UUID.randomUUID(), null,
                768, null, "doc-v1", null, "query-v1"));
        jdbc.update("UPDATE documents SET embedding_profile_id = ? WHERE id = ?", oldProfile.id(), failedDoc.getId());

        mvc.perform(post("/api/v1/documents/" + failedDoc.getId() + "/reprocess")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("UPLOADED"));

        Document reindexed = awaitStatus(failedDoc.getId(), UUID.fromString(owner.id()), DocumentStatus.COMPLETED);
        assertThat(reindexed.getEmbeddingProfileId()).isEqualTo(activeProfile.id());
        assertThat(chunkRepository.countByDocumentId(failedDoc.getId()))
                .isEqualTo(reindexed.getChunkCount().longValue());

        // PROCESSING -> 409, UPLOADED -> 409, other user -> 404
        Document procDoc = createStoredDocument(UUID.fromString(owner.id()), "busy.pdf", List.of("Busy content."));
        attemptRepository.claim(procDoc.getId(), UUID.randomUUID(), "w1", Duration.ofMinutes(5));
        mvc.perform(post("/api/v1/documents/" + procDoc.getId() + "/reprocess")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DOCUMENT_STATE"));

        Document uploadedDoc = createStoredDocument(UUID.fromString(owner.id()), "queued.pdf", List.of("Queued content."));
        mvc.perform(post("/api/v1/documents/" + uploadedDoc.getId() + "/reprocess")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DOCUMENT_STATE"));

        mvc.perform(post("/api/v1/documents/" + procDoc.getId() + "/reprocess")
                        .header("Authorization", other.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    @Test
    void concurrentReprocessAllowsOneWinnerAndRollbackDoesNotDispatchAndRejectedTaskRecovers() throws Exception {
        LoggedInUser owner = testUsers.registerAndLogin();
        Document doc = createStoredDocument(UUID.fromString(owner.id()), "race-reproc.pdf", List.of("Concurrent reprocess text."));
        jdbc.update("UPDATE documents SET status = 'FAILED', processing_attempt_count = 3 WHERE id = ?", doc.getId());

        // Rolled-back transaction publishing DocumentReprocessedEvent must not dispatch.
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Document rollbackDoc = createStoredDocument(UUID.fromString(owner.id()), "rb-reproc.pdf", List.of("Rollback text."));
        tx.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new DocumentReprocessedEvent(rollbackDoc.getId(), UUID.fromString(owner.id()), "trace-rb"));
            status.setRollbackOnly();
        });
        Thread.sleep(200);
        assertThat(documents.findByIdAndUserId(rollbackDoc.getId(), UUID.fromString(owner.id())).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.UPLOADED);
        assertThat(documents.findByIdAndUserId(rollbackDoc.getId(), UUID.fromString(owner.id())).orElseThrow()
                .getProcessingAttemptCount()).isZero();

        // Concurrent reprocess race: exactly 1 succeeds, 1 throws InvalidDocumentStateException.
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        DocumentStatusResponse resp = documentService.reprocess(UUID.fromString(owner.id()), doc.getId(), "trace-r");
                        if (resp.status() == DocumentStatus.UPLOADED) {
                            accepted.incrementAndGet();
                        }
                    } catch (InvalidDocumentStateException ex) {
                        rejected.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await();
            go.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        assertThat(accepted.get()).isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(1);
        awaitStatus(doc.getId(), UUID.fromString(owner.id()), DocumentStatus.COMPLETED);

        // Executor rejection leaves document UPLOADED; recovery sweep finishes it.
        Document satDoc = createStoredDocument(UUID.fromString(owner.id()), "saturated.pdf", List.of("Recovery after reject."));
        ThreadPoolTaskExecutor tiny = new ThreadPoolTaskExecutor();
        tiny.setCorePoolSize(1);
        tiny.setMaxPoolSize(1);
        tiny.setQueueCapacity(0);
        tiny.initialize();
        CountDownLatch blocker = new CountDownLatch(1);
        try {
            tiny.execute(() -> {
                try {
                    blocker.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            DocumentProcessingDispatcher saturatedDispatcher =
                    new DocumentProcessingDispatcher(tiny, processingService, meterRegistry);
            assertThat(saturatedDispatcher.submit(satDoc.getId(), "trace-sat")).isFalse();
        } finally {
            blocker.countDown();
            tiny.shutdown();
        }
        assertThat(documents.findByIdAndUserId(satDoc.getId(), UUID.fromString(owner.id())).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.UPLOADED);
        jdbc.update("UPDATE documents SET updated_at = now() - interval '10 minutes' WHERE id = ?", satDoc.getId());
        recoveryJob.recover();
        awaitStatus(satDoc.getId(), UUID.fromString(owner.id()), DocumentStatus.COMPLETED);
    }

    @Test
    void deletesDocumentCascadesChunksRemovesFileAfterCommitAndBlocksStaleWorkers() throws Exception {
        LoggedInUser owner = testUsers.registerAndLogin();
        LoggedInUser other = testUsers.registerAndLogin();

        Document doc = createStoredDocument(UUID.fromString(owner.id()), "delete-me.pdf", List.of("Delete test content."));
        processingService.processDocument(doc.getId());
        assertThat(chunkRepository.countByDocumentId(doc.getId())).isGreaterThanOrEqualTo(1);
        assertThat(fileStorage.exists(doc.getStorageKey())).isTrue();

        // Rolled-back transaction publishing DocumentDeletedEvent must NOT delete physical file.
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new DocumentDeletedEvent(
                    doc.getId(), UUID.fromString(owner.id()), doc.getStorageKey(), "trace-rb-del"));
            status.setRollbackOnly();
        });
        Thread.sleep(200);
        assertThat(fileStorage.exists(doc.getStorageKey())).isTrue();

        // Other user cannot delete.
        mvc.perform(delete("/api/v1/documents/" + doc.getId()).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
        assertThat(documents.existsByIdAndUserId(doc.getId(), UUID.fromString(owner.id()))).isTrue();
        assertThat(fileStorage.exists(doc.getStorageKey())).isTrue();

        // Owner deletes -> 204, row + chunks gone, file deleted asynchronously after commit.
        mvc.perform(delete("/api/v1/documents/" + doc.getId()).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());
        assertThat(documents.existsByIdAndUserId(doc.getId(), UUID.fromString(owner.id()))).isFalse();
        assertThat(chunkRepository.countByDocumentId(doc.getId())).isZero();
        awaitFileDeleted(doc.getStorageKey());

        // PROCESSING document returns 409 DOCUMENT_BUSY and keeps row + file.
        Document busyDoc = createStoredDocument(UUID.fromString(owner.id()), "busy-del.pdf", List.of("Busy delete content."));
        UUID attemptA = UUID.randomUUID();
        attemptRepository.claim(busyDoc.getId(), attemptA, "worker-a", Duration.ofSeconds(30)).orElseThrow();
        mvc.perform(delete("/api/v1/documents/" + busyDoc.getId()).header("Authorization", owner.bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DOCUMENT_BUSY"));
        assertThat(documents.existsByIdAndUserId(busyDoc.getId(), UUID.fromString(owner.id()))).isTrue();
        assertThat(fileStorage.exists(busyDoc.getStorageKey())).isTrue();

        // Expire Worker A lease, recover to UPLOADED, delete doc, prove stale Worker A cannot recreate chunks.
        jdbc.update("UPDATE documents SET lease_expires_at = now() - interval '1 second' WHERE id = ?",
                busyDoc.getId());
        attemptRepository.recoverExpiredLeases(
                processingProperties.maxAttempts(), ProcessingRecoveryJob.EXHAUSTED_FAILURE_REASON);
        mvc.perform(delete("/api/v1/documents/" + busyDoc.getId()).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            boolean won = attemptRepository.complete(busyDoc.getId(), attemptA, 1, 1, activeProfile.id());
            if (!won) {
                throw new LeaseLostException(busyDoc.getId(), attemptA);
            }
            chunkRepository.deleteByDocumentId(busyDoc.getId());
            chunkRepository.saveAll(busyDoc.getId(),
                    List.of(new TextChunk(0, "ghost chunk", 1, 1, 11)),
                    List.of(unitVector(0.5f)));
        })).isInstanceOf(LeaseLostException.class);
        assertThat(chunkRepository.countByDocumentId(busyDoc.getId())).isZero();

        // Even a direct chunk insert for a deleted document fails due to FK constraint.
        assertThatThrownBy(() -> chunkRepository.saveAll(
                busyDoc.getId(),
                List.of(new TextChunk(0, "fk blocked", 1, 1, 10)),
                List.of(unitVector(0.5f))))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Simulated orphan left behind after deletion is cleaned up by reconciliation once aged.
        StagedUpload orphanStaged = fileStorage.stagePdf(new ByteArrayInputStream(buildPdf(List.of("orphan"))), 102400);
        String orphanKey = fileStorage.promote(orphanStaged);
        Files.setLastModifiedTime(
                testStorageRoot.resolve("files").resolve(orphanKey),
                FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        StorageReconciliationJob reconciler = new StorageReconciliationJob(
                fileStorage, jdbc,
                new StorageProperties(testStorageRoot.toString(), Duration.ofHours(1), Duration.ofHours(1), true, 0.5),
                meterRegistry, false, Clock.systemUTC(), 500);
        assertThat(reconciler.reconcile().orphansDeleted()).isGreaterThanOrEqualTo(1);
        assertThat(fileStorage.exists(orphanKey)).isFalse();
    }

    private Document createStoredDocument(UUID userId, String filename, List<String> pages) throws IOException {
        byte[] pdf = buildPdf(pages);
        StagedUpload staged = fileStorage.stagePdf(new ByteArrayInputStream(pdf), 20L * 1024 * 1024);
        String storageKey = fileStorage.promote(staged);
        return documents.saveAndFlush(Document.newUploaded(
                userId, filename, storageKey, "application/pdf", staged.sizeBytes(), staged.sha256Hex()));
    }

    private Document awaitStatus(UUID docId, UUID userId, DocumentStatus expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        Document latest = null;
        while (System.nanoTime() < deadline) {
            latest = documents.findByIdAndUserId(docId, userId).orElseThrow();
            if (latest.getStatus() == expected) {
                return latest;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Document " + docId + " did not reach " + expected + "; last=" + latest);
    }

    private void awaitFileDeleted(String storageKey) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            if (!fileStorage.exists(storageKey)) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Stored file " + storageKey + " was not deleted after commit");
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
