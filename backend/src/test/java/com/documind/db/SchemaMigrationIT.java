package com.documind.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.support.AbstractIntegrationTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Verifies the Flyway V1 schema against the real pgvector image (Phase 2 exit criteria). */
class SchemaMigrationIT extends AbstractIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void pgvectorExtensionIsVersion1() {
        String version = jdbc.queryForObject(
                "SELECT extversion FROM pg_extension WHERE extname = 'vector'", String.class);
        assertThat(version).isEqualTo("1.0.0");
    }

    @Test
    void hnswIterativeScanIsEnabledByDefault() {
        // GUCs of an extension are only visible once its library is loaded in the session.
        String value = jdbc.execute((java.sql.Connection c) -> {
            try (var st = c.createStatement()) {
                st.execute("SELECT '[1,2,3]'::vector");
                try (var rs = st.executeQuery("SHOW hnsw.iterative_scan")) {
                    rs.next();
                    return rs.getString(1);
                }
            }
        });
        assertThat(value).as("pgvector 1.0 should enable iterative HNSW scans by default").isNotEqualTo("off");
    }

    @Test
    void allTablesExistAndEmbeddingColumnIs768Dimensions() {
        List<String> tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_type = 'BASE TABLE' AND table_name <> 'flyway_schema_history'
                ORDER BY table_name""", String.class);
        assertThat(tables).containsExactly("chat_messages", "conversations", "document_chunks", "documents",
                "embedding_profiles", "users");

        String type = jdbc.queryForObject("""
                SELECT format_type(atttypid, atttypmod) FROM pg_attribute
                WHERE attrelid = 'document_chunks'::regclass AND attname = 'embedding'""", String.class);
        assertThat(type).isEqualTo("vector(768)");
    }

    @Test
    void embeddingProfileUniquenessTreatsNullsAsEqual() {
        String insert = """
                INSERT INTO embedding_profiles (provider, model_name, model_revision, dimensions,
                       document_prefix, document_preprocessing_version, query_prefix, query_preprocessing_version)
                VALUES ('openai', 'null-test-model', NULL, 768, NULL, 'doc-v1', NULL, 'query-v1')""";
        jdbc.update(insert);

        assertThatThrownBy(() -> jdbc.update(insert))
                .as("UNIQUE NULLS NOT DISTINCT must reject a second identical profile with NULL revision")
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void processingDocumentRequiresAttemptAndLease() {
        UUID userId = createUser();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO documents (user_id, original_filename, storage_key, content_type, size_bytes,
                       content_hash, status)
                VALUES (?, 'a.pdf', ?, 'application/pdf', 10, repeat('a', 64), 'PROCESSING')""",
                userId, UUID.randomUUID().toString()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_documents_processing_lease");
    }

    @Test
    void conversationCannotReferenceAnotherUsersDocument() {
        UUID owner = createUser();
        UUID intruder = createUser();
        UUID documentId = jdbc.queryForObject("""
                INSERT INTO documents (user_id, original_filename, storage_key, content_type, size_bytes,
                       content_hash, status)
                VALUES (?, 'a.pdf', ?, 'application/pdf', 10, repeat('b', 64), 'UPLOADED') RETURNING id""",
                UUID.class, owner, UUID.randomUUID().toString());

        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO conversations (user_id, document_id, title) VALUES (?, ?, 'x')", intruder, documentId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_conversations_document_owner");
    }

    private UUID createUser() {
        return jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name) VALUES (?, 'x', 'Test User') RETURNING id""",
                UUID.class, UUID.randomUUID() + "@example.com");
    }
}
