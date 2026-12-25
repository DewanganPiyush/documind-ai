package com.documind.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.document.DocumentRepository;
import com.documind.document.DocumentUploadService;
import com.documind.eval.EvalMetrics.EvalReport;
import com.documind.eval.EvalMetrics.ProviderMode;
import com.documind.rag.ActiveEmbeddingProfile;
import com.documind.rag.AiProperties;
import com.documind.rag.EmbeddingService;
import com.documind.rag.RagProperties;
import com.documind.rag.RagService;
import com.documind.rag.VectorSearchRepository;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestcontainersConfiguration;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Opt-in real-provider RAG evaluation runner executed only with {@code mvn -Peval verify}.
 *
 * <p>Uses the real configured Spring AI {@link EmbeddingModel} and {@link ChatModel} (defaulting to local Ollama at
 * {@code http://localhost:11434}), never substituting fake or mocked models. Fails loudly if a fake model is wired
 * or if the real provider is unreachable.
 */
@Tag("eval")
@Testcontainers
@SpringBootTest(properties = {
        "documind.ai.validation.enabled=true",
        "documind.ai.health.ollama-probe-enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET
})
class RagEvaluationIT {

    private static final String HASH_TEMPLATE = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(TestcontainersConfiguration.PGVECTOR_IMAGE).asCompatibleSubstituteFor("postgres"));

    @TempDir
    static Path tempStorage;

    @DynamicPropertySource
    static void evalProperties(DynamicPropertyRegistry registry) {
        registry.add("documind.storage.path", () -> tempStorage.toString());
        String ollamaUrl = System.getenv().getOrDefault("OLLAMA_BASE_URL", "http://localhost:11434");
        registry.add("spring.ai.ollama.base-url", () -> ollamaUrl);
    }

    @Autowired
    EmbeddingModel embeddingModel;

    @Autowired
    ChatModel chatModel;

    @Autowired
    AiProperties aiProperties;

    @Autowired
    Environment environment;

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

    private User userA;
    private User userB;

    @AfterEach
    void tearDown() {
        if (userA != null && userA.getId() != null) {
            users.deleteById(userA.getId());
        }
        if (userB != null && userB.getId() != null) {
            users.deleteById(userB.getId());
        }
    }

    @Test
    void runsRealProviderEvaluationAndWritesTimestampedReports() throws Exception {
        EvalRunner.assertRealProviders(embeddingModel, chatModel);

        userA = users.saveAndFlush(User.newUser(
                "real-eval-a-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "Eval User A", Role.USER));
        userB = users.saveAndFlush(User.newUser(
                "real-eval-b-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "Eval User B", Role.USER));

        EvalRunner.IngestedCorpus corpus = EvalRunner.ingestCorpusThroughRealPipeline(
                uploadService, documents, userA.getId(), userB.getId(), Duration.ofMinutes(5));

        List<EvalQuestion> dataset = EvalDataset.loadDefault();
        String chatModelName = resolveChatModelName();

        EvalReport report = EvalRunner.runEvaluation(
                ProviderMode.REAL_PROVIDER,
                aiProperties.chatProvider(),
                chatModelName,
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

        Path outputDir = Path.of(System.getProperty("documind.eval.outputDir", "../eval/results"));
        EvalReportWriter.WrittenReportPaths written = EvalReportWriter.write(outputDir, report);
        System.out.println("Wrote real-provider RAG evaluation JSON: " + written.jsonPath().toAbsolutePath());
        System.out.println("Wrote real-provider RAG evaluation Markdown: " + written.markdownPath().toAbsolutePath());

        assertThat(Files.exists(written.jsonPath())).isTrue();
        assertThat(Files.exists(written.markdownPath())).isTrue();
        assertThat(report.metadata().providerMode()).isEqualTo(ProviderMode.REAL_PROVIDER);
        assertThat(report.metrics().totalUniqueQuestions()).isEqualTo(30);
        assertThat(report.metrics().totalMeasuredRuns()).isEqualTo(90);
        assertThat(report.metrics().invalidCitationsAfterValidation()).isZero();
        assertThat(report.metrics().adversarialMetrics().crossTenantLeaks()).isZero();
    }

    private String resolveChatModelName() {
        String provider = aiProperties.chatProvider();
        String key = switch (provider) {
            case "ollama" -> "spring.ai.ollama.chat.options.model";
            case "openai", "groq" -> "spring.ai.openai.chat.options.model";
            case "google-genai" -> "spring.ai.google.genai.chat.options.model";
            default -> null;
        };
        return key == null ? "unknown" : environment.getProperty(key, "unknown");
    }
}
