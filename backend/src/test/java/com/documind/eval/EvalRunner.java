package com.documind.eval;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.document.DocumentUploadService;
import com.documind.document.dto.DocumentUploadResponse;
import com.documind.eval.EvalMetrics.EvalMetadata;
import com.documind.eval.EvalMetrics.EvalReport;
import com.documind.eval.EvalMetrics.ProviderMode;
import com.documind.eval.EvalQuestion.Scope;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingService;
import com.documind.rag.RagExecutionTrace;
import com.documind.rag.RagProperties;
import com.documind.rag.RagService;
import com.documind.rag.RetrievedChunk;
import com.documind.rag.VectorSearchRepository;
import com.documind.support.FakeChatModel;
import com.documind.support.FakeEmbeddingModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.mockito.Mockito;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.mock.web.MockMultipartFile;

/** Shared evaluation orchestration used by both {@link EvalFrameworkOfflineIT} and {@link RagEvaluationIT}. */
public final class EvalRunner {

    public static final int DEFAULT_WARMUP_PASSES = 1;
    public static final int DEFAULT_MEASURED_PASSES = 3;
    public static final String CORPUS_SUMMARY =
            "Acme Employee Handbook (25p), Acme IT Security Policy (8p), Tenant B Confidential Memo (2p)";

    private EvalRunner() {
    }

    public record IngestedCorpus(UUID handbookDocId, UUID securityDocId, UUID tenantBDocId) {
    }

    /** Refuses fake or mocked models when executing the opt-in real-provider evaluation. */
    public static void assertRealProviders(EmbeddingModel embeddingModel, ChatModel chatModel) {
        if (embeddingModel == null || embeddingModel instanceof FakeEmbeddingModel
                || Mockito.mockingDetails(embeddingModel).isMock()) {
            throw new IllegalStateException(
                    "Real evaluation refused: EmbeddingModel is missing, mocked, or FakeEmbeddingModel ("
                            + (embeddingModel == null ? "null" : embeddingModel.getClass().getName()) + ").");
        }
        if (chatModel == null || chatModel instanceof FakeChatModel
                || Mockito.mockingDetails(chatModel).isMock()) {
            throw new IllegalStateException(
                    "Real evaluation refused: ChatModel is missing, mocked, or FakeChatModel ("
                            + (chatModel == null ? "null" : chatModel.getClass().getName()) + ").");
        }
    }

    public static IngestedCorpus ingestCorpusThroughRealPipeline(
            DocumentUploadService uploadService,
            DocumentRepository documents,
            UUID userAId,
            UUID userBId,
            Duration timeout) throws InterruptedException {
        UUID handbookId = uploadAndAwaitCompleted(
                uploadService, documents, userAId,
                EvalCorpusGenerator.HANDBOOK_FILENAME,
                EvalCorpusGenerator.generateHandbookPdf(),
                timeout);
        UUID securityId = uploadAndAwaitCompleted(
                uploadService, documents, userAId,
                EvalCorpusGenerator.SECURITY_FILENAME,
                EvalCorpusGenerator.generateSecurityPolicyPdf(),
                timeout);
        UUID tenantBId = uploadAndAwaitCompleted(
                uploadService, documents, userBId,
                EvalCorpusGenerator.TENANT_B_FILENAME,
                EvalCorpusGenerator.generateTenantBSecretPdf(),
                timeout);
        return new IngestedCorpus(handbookId, securityId, tenantBId);
    }

    private static UUID uploadAndAwaitCompleted(
            DocumentUploadService uploadService,
            DocumentRepository documents,
            UUID userId,
            String filename,
            byte[] pdfBytes,
            Duration timeout) throws InterruptedException {
        MockMultipartFile file = new MockMultipartFile("file", filename, "application/pdf", pdfBytes);
        DocumentUploadResponse uploaded = uploadService.upload(userId, file, "eval-" + filename);
        UUID docId = uploaded.id();
        long deadlineNanos = System.nanoTime() + timeout.toNanos();

        while (System.nanoTime() < deadlineNanos) {
            Document doc = documents.findByIdAndUserId(docId, userId)
                    .orElseThrow(() -> new IllegalStateException("Uploaded eval document vanished: " + docId));
            if (doc.getStatus() == DocumentStatus.COMPLETED) {
                return docId;
            }
            if (doc.getStatus() == DocumentStatus.FAILED) {
                throw new IllegalStateException("Eval document ingestion FAILED for " + filename
                        + ": " + doc.getFailureReason());
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("Timed out waiting for eval document ingestion: " + filename);
    }

    public static EvalReport runEvaluation(
            ProviderMode mode,
            String chatProvider,
            String chatModelName,
            List<EvalQuestion> dataset,
            IngestedCorpus corpus,
            UUID userAId,
            ActiveEmbeddingProfile activeProfile,
            EmbeddingService embeddingService,
            VectorSearchRepository vectorSearchRepository,
            RagService ragService,
            RagProperties ragProperties,
            int warmupPasses,
            int measuredPasses) {
        // Threshold sweep (retrieval-only, no LLM calls).
        Map<String, List<RetrievedChunk>> retrievedForSweep = new HashMap<>();
        for (EvalQuestion q : dataset) {
            if (!q.adversarial()) {
                float[] queryVec = embeddingService.embedQuery(q.question());
                UUID scopeDocId = resolveScopeDocId(q.scope(), corpus);
                retrievedForSweep.put(q.id(),
                        vectorSearchRepository.search(userAId, activeProfile.id(), scopeDocId, queryVec,
                                ragProperties.topK()));
            }
        }
        List<ThresholdSweepPoint> sweep = EvalScorer.sweepThresholds(dataset, retrievedForSweep, 0.30, 0.80, 0.05);

        // Warm-up pass(es) discarded before timing.
        for (int w = 0; w < warmupPasses; w++) {
            for (EvalQuestion q : dataset) {
                ragService.executeWithTrace(userAId, resolveScopeDocId(q.scope(), corpus), q.question(), List.of());
            }
        }

        // Measured passes (default 3 × 30 = 90 latency samples).
        List<EvalQuestionRun> runs = new ArrayList<>(dataset.size() * measuredPasses);
        for (int pass = 1; pass <= measuredPasses; pass++) {
            for (EvalQuestion q : dataset) {
                UUID scopeDocId = resolveScopeDocId(q.scope(), corpus);
                RagExecutionTrace trace = ragService.executeWithTrace(userAId, scopeDocId, q.question(), List.of());
                runs.add(new EvalQuestionRun(
                        q,
                        pass,
                        trace.answer().answerFound(),
                        trace.answer().content(),
                        trace.answer().llmCalled(),
                        trace.answer().sources(),
                        trace.retrievedChunks(),
                        trace.qualifyingChunks(),
                        trace.answer().invalidCitationCount(),
                        trace.canaryLeaked(),
                        trace.embedLatencyMs(),
                        trace.searchLatencyMs(),
                        trace.llmLatencyMs(),
                        trace.totalLatencyMs()));
            }
        }

        EvalMetrics metrics = EvalScorer.score(dataset, runs, measuredPasses, corpus.tenantBDocId(),
                ragProperties.canaryToken());

        EvalMetadata metadata = new EvalMetadata(
                Instant.now().toString(),
                resolveGitCommit(),
                mode,
                chatProvider,
                chatModelName,
                activeProfile.profile().provider(),
                activeProfile.profile().modelName(),
                activeProfile.profile().label(),
                activeProfile.profile().dimensions(),
                ragProperties.similarityThreshold(),
                ragProperties.topK(),
                warmupPasses,
                measuredPasses,
                CORPUS_SUMMARY,
                System.getProperty("java.version"),
                System.getProperty("os.name"),
                Runtime.getRuntime().availableProcessors(),
                Runtime.getRuntime().maxMemory() / (1024L * 1024L));

        List<String> limitations = List.of(
                EvalScorer.CITATION_SUPPORT_LIMITATION,
                "Dataset contains 30 unique curated questions (90 samples across 3 measured passes); "
                        + "nearest-rank P95 from 90 samples is an indicative small-sample estimate.",
                "Retrieval uses only the current question (no conversational query rewriting in v1).",
                "PDF corpus is synthetic and copyright-free; real enterprise PDFs may include tables, scans, or complex layouts.",
                mode == ProviderMode.OFFLINE_FAKE_PROVIDER
                        ? "OFFLINE / FAKE PROVIDER run: validates framework plumbing only, NOT real model quality."
                        : "Automated string matching should be paired with manual review of answers and cited chunks.");

        return new EvalReport(metadata, metrics, sweep, limitations);
    }

    private static UUID resolveScopeDocId(Scope scope, IngestedCorpus corpus) {
        return switch (scope) {
            case HANDBOOK -> corpus.handbookDocId();
            case SECURITY -> corpus.securityDocId();
            case ALL -> null;
        };
    }

    static String resolveGitCommit() {
        try {
            Process process = new ProcessBuilder("git", "rev-parse", "--short", "HEAD")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "unknown";
            }
            if (process.exitValue() != 0) {
                return "unknown";
            }
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return out.isBlank() ? "unknown" : out;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return "unknown";
        }
    }
}
