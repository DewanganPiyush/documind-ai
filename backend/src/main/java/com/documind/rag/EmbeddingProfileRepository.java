package com.documind.rag;

import java.sql.Types;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

/**
 * Data access for embedding profiles. Nullable components are compared with {@code IS NOT DISTINCT FROM}
 * because {@code NULL = NULL} is not true in SQL (docs/rag-implementation.md, §4.6.1).
 */
@Repository
public class EmbeddingProfileRepository {

    private static final RowMapper<EmbeddingProfile> PROFILE_ROW_MAPPER = (rs, rowNum) -> new EmbeddingProfile(
            rs.getLong("id"),
            rs.getString("provider"),
            rs.getString("model_name"),
            rs.getString("model_revision"),
            rs.getInt("dimensions"),
            rs.getString("document_prefix"),
            rs.getString("document_preprocessing_version"),
            rs.getString("query_prefix"),
            rs.getString("query_preprocessing_version"));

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

    /** Loads a single embedding profile by its primary key. */
    public Optional<EmbeddingProfile> findById(long id) {
        List<EmbeddingProfile> rows = jdbc.query("""
                SELECT id, provider, model_name, model_revision, dimensions,
                       document_prefix, document_preprocessing_version, query_prefix, query_preprocessing_version
                FROM   embedding_profiles
                WHERE  id = ?
                """, PROFILE_ROW_MAPPER, id);
        return rows.stream().findFirst();
    }

    /** Loads all requested embedding profiles in one query; missing IDs are omitted from the returned map. */
    public Map<Long, EmbeddingProfile> findAllByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        Long[] uniqueIds = ids.stream().distinct().toArray(Long[]::new);
        List<EmbeddingProfile> rows = jdbc.query("""
                SELECT id, provider, model_name, model_revision, dimensions,
                       document_prefix, document_preprocessing_version, query_prefix, query_preprocessing_version
                FROM   embedding_profiles
                WHERE  id = ANY(?)
                """, ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", uniqueIds)), PROFILE_ROW_MAPPER);
        Map<Long, EmbeddingProfile> byId = new LinkedHashMap<>();
        for (EmbeddingProfile profile : rows) {
            byId.put(profile.id(), profile);
        }
        return byId;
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
