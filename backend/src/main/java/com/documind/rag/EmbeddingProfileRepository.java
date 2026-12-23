package com.documind.rag;

import java.sql.Types;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

/**
 * Data access for embedding profiles. Nullable components are compared with {@code IS NOT DISTINCT FROM}
 * because {@code NULL = NULL} is not true in SQL (docs/rag-implementation.md, §4.6.1).
 */
@Repository
public class EmbeddingProfileRepository {

    private final JdbcTemplate jdbc;

    public EmbeddingProfileRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the persisted profile matching {@code candidate}, creating it if needed (safe under concurrency). */
    public EmbeddingProfile findOrCreate(EmbeddingProfile candidate) {
        jdbc.update("""
                INSERT INTO embedding_profiles (provider, model_name, model_revision, dimensions,
                       document_prefix, document_preprocessing_version, query_prefix, query_preprocessing_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT ON CONSTRAINT uk_embedding_profiles_identity DO NOTHING
                """,
                candidate.provider(), candidate.modelName(), nullableText(candidate.modelRevision()),
                candidate.dimensions(), nullableText(candidate.documentPrefix()),
                candidate.documentPreprocessingVersion(), nullableText(candidate.queryPrefix()),
                candidate.queryPreprocessingVersion());

        Long id = jdbc.queryForObject("""
                SELECT id FROM embedding_profiles
                WHERE  provider = ? AND model_name = ? AND dimensions = ?
                  AND  model_revision  IS NOT DISTINCT FROM ?
                  AND  document_prefix IS NOT DISTINCT FROM ?
                  AND  document_preprocessing_version = ?
                  AND  query_prefix    IS NOT DISTINCT FROM ?
                  AND  query_preprocessing_version = ?
                """, Long.class,
                candidate.provider(), candidate.modelName(), candidate.dimensions(),
                nullableText(candidate.modelRevision()), nullableText(candidate.documentPrefix()),
                candidate.documentPreprocessingVersion(), nullableText(candidate.queryPrefix()),
                candidate.queryPreprocessingVersion());
        return candidate.withId(id);
    }

    /** Number of completed documents embedded with a profile other than the active one. */
    public long countDocumentsNeedingReindex(long activeProfileId) {
        Long count = jdbc.queryForObject("""
                SELECT count(*) FROM documents
                WHERE  status = 'COMPLETED' AND embedding_profile_id IS DISTINCT FROM ?
                """, Long.class, activeProfileId);
        return count == null ? 0 : count;
    }

    /** Declared type of {@code document_chunks.embedding}, e.g. {@code vector(768)}. */
    public String embeddingColumnType() {
        return jdbc.queryForObject("""
                SELECT format_type(atttypid, atttypmod) FROM pg_attribute
                WHERE  attrelid = 'document_chunks'::regclass AND attname = 'embedding'
                """, String.class);
    }

    private static SqlParameterValue nullableText(String value) {
        return new SqlParameterValue(Types.VARCHAR, value);
    }
}
