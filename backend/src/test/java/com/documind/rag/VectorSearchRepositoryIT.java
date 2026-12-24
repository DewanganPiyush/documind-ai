package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.document.DocumentStatus;
import com.documind.ingestion.ChunkRepository;
import com.documind.ingestion.TextChunk;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeChatModel;
import com.documind.support.FakeEmbeddingModel;
import com.documind.support.TestcontainersConfiguration;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real PostgreSQL 17 + pgvector 1.0.0 tests for {@link VectorSearchRepository}, verifying HNSW index usage via
 * {@code EXPLAIN}, {@code hnsw.iterative_scan} and scan limits, selective multi-user/multi-profile/multi-doc
 * filtering, single-document scoping, and query vector validation. Uses a dedicated Testcontainers PostgreSQL
 * instance so planner statistics for {@code EXPLAIN} are never skewed by rows left behind by other tests.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "documind.ai.validation.enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET,
        "documind.storage.path=${java.io.tmpdir}/documind-test-storage"
})
@Import(VectorSearchRepositoryIT.TestAiConfig.class)
class VectorSearchRepositoryIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(TestcontainersConfiguration.PGVECTOR_IMAGE).asCompatibleSubstituteFor("postgres"));

    @TestConfiguration(proxyBeanMethods = false)
    static class TestAiConfig {
        @Bean
        EmbeddingModel fakeEmbeddingModel() {
            return new FakeEmbeddingModel(768);
        }

        @Bean
        FakeChatModel fakeChatModel() {
            return new FakeChatModel();
        }

        @Bean
        @Primary
        ModelRevisionResolver fakeModelRevisionResolver() {
            return (provider, model) -> "ollama".equals(provider)
                    ? Optional.of(TestcontainersConfiguration.FAKE_REVISION)
                    : Optional.empty();
        }
    }

    private static final int DIMENSIONS = 768;
    private static final String HASH_TEMPLATE = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @Autowired
    VectorSearchRepository vectorSearch;

    @Autowired
    ChunkRepository chunkRepository;

    @Autowired
    DocumentRepository documents;

    @Autowired
    UserRepository users;

    @Autowired
    EmbeddingProfileRepository profileRepository;

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    private User userA;
    private User userB;
    private EmbeddingProfile legacyProfile;

    @BeforeEach
    void setUp() {
        jdbc.execute("DELETE FROM documents");
        userA = users.saveAndFlush(User.newUser(
                "vec-a-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "User A", Role.USER));
        userB = users.saveAndFlush(User.newUser(
                "vec-b-" + UUID.randomUUID() + "@example.com", HASH_TEMPLATE, "User B", Role.USER));
        legacyProfile = profileRepository.findOrCreate(new EmbeddingProfile(
                null, "openai", "legacy-vec-" + UUID.randomUUID(), null,
                DIMENSIONS, null, "doc-v1", null, "query-v1"));
    }

    @AfterEach
    void tearDown() {
        if (userA != null && userA.getId() != null) {
            users.deleteById(userA.getId());
        }
        if (userB != null && userB.getId() != null) {
            users.deleteById(userB.getId());
        }
        if (legacyProfile != null && legacyProfile.id() != null) {
            jdbc.update("DELETE FROM embedding_profiles WHERE id = ?", legacyProfile.id());
        }
    }

    @Test
    void pgvectorVersionAndHnswIterativeScanSettingsVerified() {
        String version = jdbc.queryForObject(
                "SELECT extversion FROM pg_extension WHERE extname = 'vector'", String.class);
        assertThat(version).isEqualTo("1.0.0");

        String iterativeScan = showPgvectorGuc("hnsw.iterative_scan");
        String efSearch = showPgvectorGuc("hnsw.ef_search");
        String maxScanTuples = showPgvectorGuc("hnsw.max_scan_tuples");

        assertThat(iterativeScan).isIn("strict_order", "relaxed_order");
        assertThat(Integer.parseInt(efSearch)).isGreaterThan(0);
        assertThat(Integer.parseInt(maxScanTuples)).isGreaterThanOrEqualTo(20_000);
    }

    @Test
    void selectiveFilteringUsesHnswIndexAndReturnsAllTopKDespiteDistractors() {
        // Use a smooth 3D manifold embedded in 768D so layer-0 HNSW edges remain connected across similarity
        // bands instead of forming a disconnected clique around one axis.

        // Distractor 1: User B (active profile) — 20 COMPLETED docs * 60 chunks = 1,200 chunks spanning 0.995..0.875.
        int globalIdx = 0;
        for (int d = 0; d < 20; d++) {
            Document otherDoc = saveDoc(userB.getId(), "userb-" + d + ".pdf", DocumentStatus.COMPLETED,
                    activeProfile.id());
            insertManifoldChunks(otherDoc.getId(), "User B secret distractor ", 60, 0.995, 0.875, globalIdx, 1);
            globalIdx += 60;
        }

        // Distractor 2: User A (legacy profile) — 10 COMPLETED docs * 40 chunks = 400 chunks spanning 0.990..0.865.
        for (int d = 0; d < 10; d++) {
            Document legacyDoc = saveDoc(userA.getId(), "legacy-" + d + ".pdf", DocumentStatus.COMPLETED,
                    legacyProfile.id());
            insertManifoldChunks(legacyDoc.getId(), "Legacy profile chunk ", 40, 0.990, 0.865, globalIdx, 1);
            globalIdx += 40;
        }

        // Distractor 3: User A non-COMPLETED documents (UPLOADED & FAILED) spanning 0.95..0.87.
        Document uploadedDoc = saveDoc(userA.getId(), "uploaded.pdf", DocumentStatus.UPLOADED, null);
        insertManifoldChunks(uploadedDoc.getId(), "Uploaded chunk ", 10, 0.95, 0.91, globalIdx, 1);
        globalIdx += 10;
        Document failedDoc = saveDoc(userA.getId(), "failed.pdf", DocumentStatus.FAILED, activeProfile.id());
        insertManifoldChunks(failedDoc.getId(), "Failed chunk ", 10, 0.91, 0.87, globalIdx, 1);
        globalIdx += 10;

        // Target User A (active profile): 3 COMPLETED docs with 5 target chunks (0.85..0.81) + 800 background chunks
        // spanning 0.50..-0.30 (2,425 total rows) so PostgreSQL naturally picks idx_chunks_embedding_hnsw.
        Document doc1 = saveDoc(userA.getId(), "handbook.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        Document doc2 = saveDoc(userA.getId(), "policy.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        Document doc3 = saveDoc(userA.getId(), "appendix.pdf", DocumentStatus.COMPLETED, activeProfile.id());

        List<TextChunk> doc1Chunks = new ArrayList<>();
        List<float[]> doc1Vecs = new ArrayList<>();
        doc1Chunks.add(new TextChunk(0, "Target #1 annual leave", 2, 2, 22));
        doc1Vecs.add(unitVectorOnManifold(0.85, 0.00));
        doc1Chunks.add(new TextChunk(1, "Target #3 remote work", 4, 5, 21));
        doc1Vecs.add(unitVectorOnManifold(0.83, 0.30));
        doc1Chunks.add(new TextChunk(2, "Target #5 expenses", 9, 9, 18));
        doc1Vecs.add(unitVectorOnManifold(0.81, 0.60));
        addManifoldBackground(doc1Chunks, doc1Vecs, 3, "Background doc1 ", 300, 0.50, 0.20, 10, 0);
        chunkRepository.saveAll(doc1.getId(), doc1Chunks, doc1Vecs);

        List<TextChunk> doc2Chunks = new ArrayList<>();
        List<float[]> doc2Vecs = new ArrayList<>();
        doc2Chunks.add(new TextChunk(0, "Target #2 security baseline", 1, 1, 27));
        doc2Vecs.add(unitVectorOnManifold(0.84, 0.15));
        doc2Chunks.add(new TextChunk(1, "Target #4 incident response", 6, 7, 27));
        doc2Vecs.add(unitVectorOnManifold(0.82, 0.45));
        addManifoldBackground(doc2Chunks, doc2Vecs, 2, "Background doc2 ", 300, 0.20, -0.10, 8, 300);
        chunkRepository.saveAll(doc2.getId(), doc2Chunks, doc2Vecs);

        insertManifoldChunks(doc3.getId(), "Background doc3 ", 200, -0.10, -0.30, 600, 1);

        // Update planner statistics so EXPLAIN evaluates the real distribution.
        jdbc.execute("ANALYZE documents");
        jdbc.execute("ANALYZE document_chunks");

        float[] query = unitVectorOnManifold(1.0, 0.0);
        List<String> planLines = vectorSearch.explainAllDocumentsPlan(userA.getId(), activeProfile.id(), query, 5);
        String planText = String.join("\n", planLines);
        assertThat(planText)
                .as("Expected HNSW index scan in EXPLAIN plan, got:\n%s", planText)
                .contains("idx_chunks_embedding_hnsw");

        // Prove distractors saturate ef_search=40 when iterative scan is disabled.
        TransactionTemplate readTx = new TransactionTemplate(transactionManager);
        readTx.setReadOnly(true);
        List<RetrievedChunk> withoutIterativeScan = readTx.execute(status -> {
            jdbc.execute("SET LOCAL hnsw.iterative_scan = 'off'");
            return vectorSearch.search(userA.getId(), activeProfile.id(), null, query, 5);
        });
        assertThat(withoutIterativeScan)
                .as("Without hnsw.iterative_scan, 1,620 closer distractors should starve top-5 results")
                .hasSizeLessThan(5);

        // With pgvector 1.0 default iterative scan enabled, all 5 target chunks are returned in exact order.
        List<RetrievedChunk> results = vectorSearch.search(userA.getId(), activeProfile.id(), null, query, 5);
        assertThat(results).hasSize(5);
        assertThat(results).extracting(RetrievedChunk::content).containsExactly(
                "Target #1 annual leave",
                "Target #2 security baseline",
                "Target #3 remote work",
                "Target #4 incident response",
                "Target #5 expenses");
        assertThat(results).extracting(RetrievedChunk::documentId).containsExactly(
                doc1.getId(), doc2.getId(), doc1.getId(), doc2.getId(), doc1.getId());
        assertThat(results).extracting(RetrievedChunk::documentName).containsExactly(
                "handbook.pdf", "policy.pdf", "handbook.pdf", "policy.pdf", "handbook.pdf");
        assertThat(results).extracting(RetrievedChunk::pageStart).containsExactly(2, 1, 4, 6, 9);
        assertThat(results).extracting(RetrievedChunk::pageEnd).containsExactly(2, 1, 5, 7, 9);
        for (int i = 0; i < results.size() - 1; i++) {
            assertThat(results.get(i).similarity()).isGreaterThan(results.get(i + 1).similarity());
        }
    }

    @Test
    void singleDocumentScopeFiltersToOneDocumentAndBlocksCrossUserAccess() {
        Document doc1 = saveDoc(userA.getId(), "doc1.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        Document doc2 = saveDoc(userA.getId(), "doc2.pdf", DocumentStatus.COMPLETED, activeProfile.id());
        Document legacyDoc = saveDoc(userA.getId(), "legacy.pdf", DocumentStatus.COMPLETED, legacyProfile.id());

        chunkRepository.saveAll(doc1.getId(),
                List.of(new TextChunk(0, "Only doc1", 1, 1, 9)),
                List.of(unitVectorOnManifold(0.90, 0.2)));
        chunkRepository.saveAll(doc2.getId(),
                List.of(new TextChunk(0, "Only doc2", 1, 1, 9)),
                List.of(unitVectorOnManifold(0.99, 0.4)));
        chunkRepository.saveAll(legacyDoc.getId(),
                List.of(new TextChunk(0, "Legacy doc", 1, 1, 10)),
                List.of(unitVectorOnManifold(0.99, 0.6)));

        float[] query = unitVectorOnManifold(1.0, 0.0);

        List<RetrievedChunk> scoped = vectorSearch.search(userA.getId(), activeProfile.id(), doc1.getId(), query, 5);
        assertThat(scoped).extracting(RetrievedChunk::content).containsExactly("Only doc1");

        List<RetrievedChunk> crossUser = vectorSearch.search(userB.getId(), activeProfile.id(), doc1.getId(), query, 5);
        assertThat(crossUser).isEmpty();

        List<RetrievedChunk> wrongProfile =
                vectorSearch.search(userA.getId(), activeProfile.id(), legacyDoc.getId(), query, 5);
        assertThat(wrongProfile).isEmpty();
    }

    @Test
    void rejectsInvalidQueryVectorsAndInvalidArguments() {
        float[] valid = unitVectorOnManifold(1.0, 0.0);
        float[] wrongDim = new float[10];
        wrongDim[0] = 1.0f;
        float[] withNaN = unitVectorOnManifold(1.0, 0.0);
        withNaN[5] = Float.NaN;
        float[] allZero = new float[DIMENSIONS];

        assertThatThrownBy(() -> vectorSearch.search(userA.getId(), activeProfile.id(), null, wrongDim, 5))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);
        assertThatThrownBy(() -> vectorSearch.search(userA.getId(), activeProfile.id(), null, withNaN, 5))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);
        assertThatThrownBy(() -> vectorSearch.search(userA.getId(), activeProfile.id(), null, allZero, 5))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);
        assertThatThrownBy(() -> vectorSearch.search(userA.getId(), activeProfile.id(), null, valid, 0))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    private String showPgvectorGuc(String gucName) {
        return jdbc.execute((Connection c) -> {
            try (var st = c.createStatement()) {
                st.execute("SELECT '[1,2,3]'::vector");
                try (var rs = st.executeQuery("SHOW " + gucName)) {
                    rs.next();
                    return rs.getString(1);
                }
            }
        });
    }

    private Document saveDoc(UUID userId, String filename, DocumentStatus status, Long profileId) {
        Document doc = documents.saveAndFlush(Document.newUploaded(
                userId, filename, UUID.randomUUID() + ".pdf", "application/pdf", 100L,
                UUID.randomUUID().toString().replace("-", "").repeat(2)));
        jdbc.update("UPDATE documents SET status = ?, embedding_profile_id = ? WHERE id = ?",
                status.name(), profileId, doc.getId());
        return doc;
    }

    private void insertManifoldChunks(UUID documentId, String prefix, int count, double startCos, double endCos,
            int azimuthOffset, int pageStart) {
        List<TextChunk> chunks = new ArrayList<>(count);
        List<float[]> vectors = new ArrayList<>(count);
        addManifoldBackground(chunks, vectors, 0, prefix, count, startCos, endCos, pageStart, azimuthOffset);
        chunkRepository.saveAll(documentId, chunks, vectors);
    }

    private static void addManifoldBackground(List<TextChunk> chunks, List<float[]> vectors, int startChunkIndex,
            String prefix, int count, double startCos, double endCos, int pageStart, int azimuthOffset) {
        for (int i = 0; i < count; i++) {
            String text = prefix + i;
            int page = pageStart + i;
            double fraction = count <= 1 ? 0.0 : (double) i / (count - 1);
            double cos = startCos + (endCos - startCos) * fraction;
            double azimuth = ((azimuthOffset + i) % 360) * (2.0 * Math.PI / 360.0);
            chunks.add(new TextChunk(startChunkIndex + i, text, page, page, text.length()));
            vectors.add(unitVectorOnManifold(cos, azimuth));
        }
    }

    private static float[] unitVectorOnManifold(double cos, double azimuthRadians) {
        float[] v = new float[DIMENSIONS];
        double sin = Math.sqrt(Math.max(0.0, 1.0 - cos * cos));
        v[0] = (float) cos;
        v[1] = (float) (sin * Math.cos(azimuthRadians));
        v[2] = (float) (sin * Math.sin(azimuthRadians));
        return v;
    }
}
