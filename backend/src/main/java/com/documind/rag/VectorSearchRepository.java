package com.documind.rag;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Ownership-scoped, embedding-profile-filtered pgvector cosine similarity search (docs/rag-implementation.md, §4.2).
 *
 * <p>{@code ORDER BY} intentionally contains only the single distance expression {@code c.embedding <=> CAST(? AS vector)}
 * so PostgreSQL can use the HNSW index ({@code idx_chunks_embedding_hnsw}) with pgvector 1.0 iterative scans under
 * selective user/profile filters.
 */
@Repository
public class VectorSearchRepository {

    static final String SEARCH_ALL_DOCUMENTS_SQL = """
            SELECT c.id, c.document_id, d.original_filename, c.content, c.page_start, c.page_end,
                   1 - (c.embedding <=> CAST(? AS vector)) AS similarity
            FROM   document_chunks c
            JOIN   documents d ON d.id = c.document_id
            WHERE  d.user_id = ?
              AND  d.status  = 'COMPLETED'
              AND  d.embedding_profile_id = ?
            ORDER  BY c.embedding <=> CAST(? AS vector)
            LIMIT  ?
            """;

    static final String SEARCH_SINGLE_DOCUMENT_SQL = """
            SELECT c.id, c.document_id, d.original_filename, c.content, c.page_start, c.page_end,
                   1 - (c.embedding <=> CAST(? AS vector)) AS similarity
            FROM   document_chunks c
            JOIN   documents d ON d.id = c.document_id
            WHERE  d.user_id = ?
              AND  d.status  = 'COMPLETED'
              AND  d.embedding_profile_id = ?
              AND  d.id = ?
            ORDER  BY c.embedding <=> CAST(? AS vector)
            LIMIT  ?
            """;

    private static final RowMapper<RetrievedChunk> CHUNK_ROW_MAPPER = (rs, rowNum) -> new RetrievedChunk(
            rs.getLong("id"),
            rs.getObject("document_id", UUID.class),
            rs.getString("original_filename"),
            rs.getString("content"),
            rs.getInt("page_start"),
            rs.getInt("page_end"),
            rs.getDouble("similarity"));

    private final JdbcTemplate jdbc;
    private final int expectedDimensions;

    public VectorSearchRepository(JdbcTemplate jdbc, EmbeddingProperties embeddingProperties) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc must not be null");
        this.expectedDimensions = Objects.requireNonNull(embeddingProperties, "embeddingProperties must not be null")
                .dimensions();
    }

    /**
     * Searches the authenticated user's {@code COMPLETED} chunks matching {@code activeProfileId}.
     * When {@code documentId} is {@code null}, searches across all of the user's compatible documents.
     */
    public List<RetrievedChunk> search(UUID userId, long activeProfileId, UUID documentId, float[] queryVector,
            int topK) {
        Objects.requireNonNull(userId, "userId must not be null");
        if (topK < 1) {
            throw new IllegalArgumentException("topK must be >= 1");
        }
        EmbeddingService.validateVector(queryVector, expectedDimensions);
        String vectorLiteral = PgVectorFormat.format(queryVector, expectedDimensions);

        if (documentId == null) {
            return jdbc.query(SEARCH_ALL_DOCUMENTS_SQL, CHUNK_ROW_MAPPER,
                    vectorLiteral, userId, activeProfileId, vectorLiteral, topK);
        }
        return jdbc.query(SEARCH_SINGLE_DOCUMENT_SQL, CHUNK_ROW_MAPPER,
                vectorLiteral, userId, activeProfileId, documentId, vectorLiteral, topK);
    }

    /** Executes {@code EXPLAIN} for the exact all-documents production query (used by integration tests). */
    List<String> explainAllDocumentsPlan(UUID userId, long activeProfileId, float[] queryVector, int topK) {
        Objects.requireNonNull(userId, "userId must not be null");
        if (topK < 1) {
            throw new IllegalArgumentException("topK must be >= 1");
        }
        EmbeddingService.validateVector(queryVector, expectedDimensions);
        String vectorLiteral = PgVectorFormat.format(queryVector, expectedDimensions);

        return jdbc.queryForList("EXPLAIN " + SEARCH_ALL_DOCUMENTS_SQL, String.class,
                vectorLiteral, userId, activeProfileId, vectorLiteral, topK);
    }
}
