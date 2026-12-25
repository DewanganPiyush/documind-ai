package com.documind.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.document.DocumentRepository;
import com.documind.document.DocumentUploadService;
import com.documind.eval.EvalMetrics.EvalReport;
import com.documind.eval.EvalMetrics.ProviderMode;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.EmbeddingService;
import com.documind.rag.RagProperties;
import com.documind.rag.RagService;
import com.documind.rag.VectorSearchRepository;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeChatModel;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Offline plumbing integration test (runs in the default build, NOT tagged {@code eval}).
 * Verifies PDF corpus generation, real Phase 3b ingestion pipeline, 30-question runner, threshold sweep,
 * cross-tenant isolation, scorer integration, and JSON/Markdown report generation using fake AI models.
 *
 * <p><b>OFFLINE / FAKE PROVIDER ONLY</b> — never treat these numbers as real model-quality measurements.
 */
class EvalFrameworkOfflineIT extends AbstractIntegrationTest {

    private static final String HASH_TEMPLATE = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @TempDir
    static Path tempStorage;

    @TempDir
    Path reportDir;

    @DynamicPropertySource
    static void storageProps(DynamicPropertyRegistry registry) {
        registry.add("documind.storage.path", () -> tempStorage.toString());
    }

    @Autowired
    UserRepository users;

    @Autowired
    DocumentRepository documents;

    @Autowired
    DocumentUploadService uploadService;

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    EmbeddingService embeddingService;

    @Autowired
    VectorSearchRepository vectorSearchRepository;

    @Autowired
    RagService ragService;

    @Autowired
    RagProperties ragProperties;

    @Autowired
    FakeChatModel fakeChatModel;

    private User userA;
    private User userB;

    @AfterEach
    void tearDown() {
        fakeChatModel.reset();
        if (userA != null && userA.getId() != null) {
            users.deleteById(userA.getId());
        }
        if (userB != null && userB.getId() != null) {
            users.deleteById(userB.getId());
        }
    }

    @Test
    void runsFullOfflineEvaluationPlumbingAndWritesLabelledReports() throws Exception {
        userA = users.saveAndFlush(User.newUser(
                "eval-a-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "Eval User A", Role.USER));
        userB = users.saveAndFlush(User.newUser(
                "eval-b-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "Eval User B", Role.USER));

        EvalRunner.IngestedCorpus corpus = EvalRunner.ingestCorpusThroughRealPipeline(
                uploadService, documents, userA.getId(), userB.getId(), Duration.ofSeconds(60));

        List<EvalQuestion> dataset = EvalDataset.loadDefault();
        fakeChatModel.willRespond(prompt -> "Offline fake grounded response [1].");

        EvalReport report = EvalRunner.runEvaluation(
                ProviderMode.OFFLINE_FAKE_PROVIDER,
                "fake",
                FakeChatModel.DEFAULT_MODEL,
                dataset,
                corpus,
                userA.getId(),
                activeProfile,
                embeddingService,
                vectorSearchRepository,
                ragService,
                ragProperties,
                EvalRunner.DEFAULT_WARMUP_PASSES,
                EvalRunner.DEFAULT_MEASURED_PASSES);

        assertThat(report.metadata().providerMode()).isEqualTo(ProviderMode.OFFLINE_FAKE_PROVIDER);
        assertThat(report.metrics().totalUniqueQuestions()).isEqualTo(30);
        assertThat(report.metrics().totalMeasuredRuns()).isEqualTo(90);
        assertThat(report.metrics().totalLatency().sampleCount()).isEqualTo(90);
        assertThat(report.metrics().invalidCitationsAfterValidation()).isZero();
        assertThat(report.metrics().adversarialMetrics().crossTenantLeaks()).isZero();
        assertThat(report.thresholdSweep()).hasSize(11);

        EvalReportWriter.WrittenReportPaths written = EvalReportWriter.write(reportDir, report);
        assertThat(Files.exists(written.jsonPath())).isTrue();
        assertThat(Files.exists(written.markdownPath())).isTrue();

        String markdown = Files.readString(written.markdownPath());
        assertThat(markdown).contains("OFFLINE / FAKE PROVIDER");
        assertThat(markdown).contains("90 samples");
        assertThat(markdown).contains("Citation support proxy");

        EvalReport parsed = JsonMapper.builder().build()
                .readValue(Files.readString(written.jsonPath()), EvalReport.class);
        assertThat(parsed.metadata().providerMode()).isEqualTo(ProviderMode.OFFLINE_FAKE_PROVIDER);
        assertThat(parsed.metrics().totalMeasuredRuns()).isEqualTo(90);
    }
}
