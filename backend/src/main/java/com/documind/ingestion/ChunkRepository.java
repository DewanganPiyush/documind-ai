package com.documind.ingestion;

import com.documind.rag.EmbeddingProperties;
import com.documind.rag.EmbeddingService;
import com.documind.rag.PgVectorFormat;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JDBC batch persistence for {@code document_chunks} (no JPA entity — chunks are append-only rows holding
 * pgvector embeddings). All SQL uses parameter binding and {@code CAST(? AS vector)}.
 */
@Repository
public class ChunkRepository {

    static final int JDBC_BATCH_SIZE = 200;

    private static final String INSERT_SQL = """
            INSERT INTO document_chunks
                (document_id, chunk_index, content, page_start, page_end, char_count, embedding)
            VALUES (?, ?, ?, ?, ?, ?, CAST(? AS vector))
            """;

    private static final String DELETE_BY_DOCUMENT_SQL =
            "DELETE FROM document_chunks WHERE document_id = ?";

    private static final String FIND_BY_DOCUMENT_SQL = """
            SELECT id, document_id, chunk_index, content, page_start, page_end, char_count,
                   vector_dims(embedding) AS embedding_dimensions, created_at
            FROM   document_chunks
            WHERE  document_id = ?
            ORDER  BY chunk_index ASC
            """;

    private static final String COUNT_BY_DOCUMENT_SQL =
            "SELECT count(*) FROM document_chunks WHERE document_id = ?";

    private static final RowMapper<StoredChunk> STORED_CHUNK_ROW_MAPPER = (rs, rowNum) -> {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new StoredChunk(
                rs.getLong("id"),
                rs.getObject("document_id", UUID.class),
                rs.getInt("chunk_index"),
                rs.getString("content"),
                rs.getInt("page_start"),
                rs.getInt("page_end"),
                rs.getInt("char_count"),
                rs.getInt("embedding_dimensions"),
                createdAt == null ? null : createdAt.toInstant());
    };

    private final JdbcTemplate jdbc;
    private final int expectedDimensions;

    public ChunkRepository(JdbcTemplate jdbc, EmbeddingProperties embeddingProperties) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc must not be null");
        this.expectedDimensions = Objects.requireNonNull(embeddingProperties, "embeddingProperties must not be null")
                .dimensions();
    }

    /**
     * Validates all chunks and embeddings before inserting them in JDBC batches. Fails fast with no database
     * writes if any vector fails validation or if the list sizes differ.
     */
    @Transactional
    public void saveAll(UUID documentId, List<TextChunk> chunks, List<float[]> embeddings) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Objects.requireNonNull(chunks, "chunks must not be null");
        Objects.requireNonNull(embeddings, "embeddings must not be null");
        if (chunks.size() != embeddings.size()) {
            throw new IllegalArgumentException(
                    "Chunk count (%d) does not match embedding count (%d)."
                            .formatted(chunks.size(), embeddings.size()));
        }
        if (chunks.isEmpty()) {
            return;
        }

        List<ChunkWithVector> prepared = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            TextChunk chunk = Objects.requireNonNull(chunks.get(i),
                    "chunk at index " + i + " must not be null");
            float[] vector = embeddings.get(i);
            EmbeddingService.validateVector(vector, expectedDimensions);
            String literal = PgVectorFormat.format(vector, expectedDimensions);
            prepared.add(new ChunkWithVector(chunk, literal));
        }

        for (int start = 0; start < prepared.size(); start += JDBC_BATCH_SIZE) {
            List<ChunkWithVector> batch = prepared.subList(start, Math.min(start + JDBC_BATCH_SIZE, prepared.size()));
            jdbc.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    ChunkWithVector item = batch.get(i);
                    ps.setObject(1, documentId);
                    ps.setInt(2, item.chunk().chunkIndex());
                    ps.setString(3, item.chunk().content());
                    ps.setInt(4, item.chunk().pageStart());
                    ps.setInt(5, item.chunk().pageEnd());
                    ps.setInt(6, item.chunk().charCount());
                    ps.setString(7, item.vectorLiteral());
                }

                @Override
                public int getBatchSize() {
                    return batch.size();
                }
            });
        }
    }

    /** Deletes all stored chunks belonging to {@code documentId}. */
    @Transactional
    public int deleteByDocumentId(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        return jdbc.update(DELETE_BY_DOCUMENT_SQL, documentId);
    }

    /** Returns persisted chunk metadata (with stored vector dimensions) ordered by {@code chunk_index}. */
    public List<StoredChunk> findByDocumentIdOrderByChunkIndex(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        return jdbc.query(FIND_BY_DOCUMENT_SQL, STORED_CHUNK_ROW_MAPPER, documentId);
    }

    /** Returns the number of persisted chunks for {@code documentId}. */
    public long countByDocumentId(UUID documentId) {
        Objects.requireNonNull(documentId, "documentId must not be null");
        Long count = jdbc.queryForObject(COUNT_BY_DOCUMENT_SQL, Long.class, documentId);
        return count == null ? 0L : count;
    }

    private record ChunkWithVector(TextChunk chunk, String vectorLiteral) {
    }

    /** Read model for persisted rows of {@code document_chunks}. */
    public record StoredChunk(
            long id,
            UUID documentId,
            int chunkIndex,
            String content,
            int pageStart,
            int pageEnd,
            int charCount,
            int embeddingDimensions,
            Instant createdAt) {
    }
}
