package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.document.Document;
import com.documind.document.DocumentRepository;
import com.documind.rag.EmbeddingDimensionMismatchException;
import com.documind.rag.PgVectorFormat;
import com.documind.support.AbstractIntegrationTest;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class ChunkRepositoryIT extends AbstractIntegrationTest {

    private static final int DIMENSIONS = 768;

    @Autowired
    ChunkRepository chunkRepository;

    @Autowired
    DocumentRepository documentRepository;

    @Autowired
    UserRepository userRepository;

    @Autowired
    JdbcTemplate jdbc;

    private User owner;
    private Document document;
    private Document otherDocument;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = userRepository.saveAndFlush(User.newUser(
                "chunks-" + suffix + "@example.com",
                "$2a$10$dummyhashfortests000000000000000000000000000000000000",
                "Chunk Tester",
                Role.USER));
        document = documentRepository.saveAndFlush(Document.newUploaded(
                owner.getId(), "handbook.pdf", "test/" + UUID.randomUUID() + ".pdf",
                "application/pdf", 1024L, hashFor("doc-a-" + suffix)));
        otherDocument = documentRepository.saveAndFlush(Document.newUploaded(
                owner.getId(), "policy.pdf", "test/" + UUID.randomUUID() + ".pdf",
                "application/pdf", 2048L, hashFor("doc-b-" + suffix)));
    }

    @AfterEach
    void tearDown() {
        if (owner != null && owner.getId() != null) {
            userRepository.deleteById(owner.getId());
        }
    }

    @Test
    void savesAndReadsValidChunksWithExactVectorDimensionsContentAndOrdering() {
        List<TextChunk> chunks = List.of(
                new TextChunk(0, "First chunk text", 1, 1, "First chunk text".length()),
                new TextChunk(1, "Spanning chunk text across pages", 1, 2, "Spanning chunk text across pages".length()),
                new TextChunk(2, "Final chunk on page three", 3, 3, "Final chunk on page three".length()));
        List<float[]> embeddings = List.of(
                unitVector(0.1f, 0.2f),
                unitVector(-0.3f, 0.4f),
                unitVector(0.5f, -0.6f));

        chunkRepository.saveAll(document.getId(), chunks, embeddings);

        assertThat(chunkRepository.countByDocumentId(document.getId())).isEqualTo(3);
        List<ChunkRepository.StoredChunk> stored = chunkRepository.findByDocumentIdOrderByChunkIndex(document.getId());
        assertThat(stored).hasSize(3);
        for (int i = 0; i < 3; i++) {
            ChunkRepository.StoredChunk row = stored.get(i);
            assertThat(row.documentId()).isEqualTo(document.getId());
            assertThat(row.chunkIndex()).isEqualTo(i);
            assertThat(row.content()).isEqualTo(chunks.get(i).content());
            assertThat(row.pageStart()).isEqualTo(chunks.get(i).pageStart());
            assertThat(row.pageEnd()).isEqualTo(chunks.get(i).pageEnd());
            assertThat(row.charCount()).isEqualTo(chunks.get(i).charCount());
            assertThat(row.embeddingDimensions()).isEqualTo(DIMENSIONS);
            assertThat(row.createdAt()).isNotNull();

            Double distance = jdbc.queryForObject(
                    "SELECT embedding <=> CAST(? AS vector) FROM document_chunks WHERE id = ?",
                    Double.class,
                    PgVectorFormat.format(embeddings.get(i), DIMENSIONS),
                    row.id());
            assertThat(distance).isNotNull().isLessThan(1e-6);
        }
    }

    @Test
    void persistsMultipleJdbcBatchesInOrder() {
        int totalChunks = 250; // exceeds JDBC_BATCH_SIZE = 200
        List<TextChunk> chunks = new ArrayList<>(totalChunks);
        List<float[]> embeddings = new ArrayList<>(totalChunks);
        for (int i = 0; i < totalChunks; i++) {
            String content = "Batch chunk number " + i;
            int page = (i / 10) + 1;
            chunks.add(new TextChunk(i, content, page, page, content.length()));
            embeddings.add(unitVector(0.01f * (i + 1), -0.02f * (i + 1)));
        }

        chunkRepository.saveAll(document.getId(), chunks, embeddings);

        List<ChunkRepository.StoredChunk> stored = chunkRepository.findByDocumentIdOrderByChunkIndex(document.getId());
        assertThat(stored).hasSize(totalChunks);
        assertThat(stored.getFirst().chunkIndex()).isEqualTo(0);
        assertThat(stored.getLast().chunkIndex()).isEqualTo(totalChunks - 1);
        assertThat(stored.getLast().content()).isEqualTo("Batch chunk number 249");
        assertThat(stored.getLast().embeddingDimensions()).isEqualTo(DIMENSIONS);
    }

    @Test
    void deleteByDocumentIdRemovesOnlyTargetDocumentChunks() {
        chunkRepository.saveAll(document.getId(),
                List.of(new TextChunk(0, "Target chunk", 1, 1, "Target chunk".length())),
                List.of(unitVector(0.1f, 0.2f)));
        chunkRepository.saveAll(otherDocument.getId(),
                List.of(new TextChunk(0, "Other chunk", 1, 1, "Other chunk".length())),
                List.of(unitVector(0.3f, 0.4f)));

        int deleted = chunkRepository.deleteByDocumentId(document.getId());

        assertThat(deleted).isEqualTo(1);
        assertThat(chunkRepository.countByDocumentId(document.getId())).isZero();
        assertThat(chunkRepository.countByDocumentId(otherDocument.getId())).isEqualTo(1);
    }

    @Test
    void rejectsInvalidVectorsAndMismatchedCountsBeforeAnyInsert() {
        TextChunk validChunk = new TextChunk(0, "Valid chunk", 1, 1, "Valid chunk".length());
        TextChunk secondChunk = new TextChunk(1, "Second chunk", 1, 1, "Second chunk".length());
        float[] validVector = unitVector(0.1f, 0.2f);

        // Wrong dimensions (512 instead of 768) on second item must reject whole batch before insert
        assertThatThrownBy(() -> chunkRepository.saveAll(document.getId(),
                List.of(validChunk, secondChunk),
                List.of(validVector, new float[512])))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);
        assertThat(chunkRepository.countByDocumentId(document.getId())).isZero();

        float[] withNaN = unitVector(0.1f, 0.2f);
        withNaN[5] = Float.NaN;
        assertThatThrownBy(() -> chunkRepository.saveAll(document.getId(), List.of(validChunk), List.of(withNaN)))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);

        float[] withPosInf = unitVector(0.1f, 0.2f);
        withPosInf[6] = Float.POSITIVE_INFINITY;
        assertThatThrownBy(() -> chunkRepository.saveAll(document.getId(), List.of(validChunk), List.of(withPosInf)))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);

        float[] withNegInf = unitVector(0.1f, 0.2f);
        withNegInf[7] = Float.NEGATIVE_INFINITY;
        assertThatThrownBy(() -> chunkRepository.saveAll(document.getId(), List.of(validChunk), List.of(withNegInf)))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);

        assertThatThrownBy(() -> chunkRepository.saveAll(document.getId(),
                List.of(validChunk), List.of(new float[DIMENSIONS])))
                .isInstanceOf(EmbeddingDimensionMismatchException.class);

        assertThatThrownBy(() -> chunkRepository.saveAll(document.getId(),
                List.of(validChunk, secondChunk), List.of(validVector)))
                .isInstanceOf(org.springframework.dao.InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Chunk count (2) does not match embedding count (1)");

        assertThat(chunkRepository.countByDocumentId(document.getId())).isZero();
    }

    @Test
    void emptyInputIsANoOpAndDocumentDeletionCascades() {
        chunkRepository.saveAll(document.getId(), List.of(), List.of());
        assertThat(chunkRepository.countByDocumentId(document.getId())).isZero();

        chunkRepository.saveAll(document.getId(),
                List.of(new TextChunk(0, "Cascade me", 1, 1, "Cascade me".length())),
                List.of(unitVector(0.2f, 0.3f)));
        assertThat(chunkRepository.countByDocumentId(document.getId())).isEqualTo(1);

        documentRepository.deleteById(document.getId());
        documentRepository.flush();
        assertThat(chunkRepository.countByDocumentId(document.getId())).isZero();
    }

    private static float[] unitVector(float first, float second) {
        float[] vector = new float[DIMENSIONS];
        Arrays.fill(vector, 0.001f);
        vector[0] = first;
        vector[1] = second;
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

    private static String hashFor(String seed) {
        String hex = Integer.toHexString(seed.hashCode());
        return (hex + "0".repeat(64)).substring(0, 64);
    }
}
