-- DocuMind AI - initial schema (approved Phase 1 design, docs/database-design.md)
-- PostgreSQL 17 + pgvector 1.0. Requires PostgreSQL 15+ for UNIQUE NULLS NOT DISTINCT.

CREATE EXTENSION IF NOT EXISTS vector;

-- ---------------------------------------------------------------------------
-- users
-- ---------------------------------------------------------------------------
CREATE TABLE users (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    email          VARCHAR(255) NOT NULL,              -- stored lower-cased by the application
    password_hash  VARCHAR(100) NOT NULL,
    full_name      VARCHAR(100) NOT NULL,
    role           VARCHAR(20)  NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN')),
    enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    token_version  INT          NOT NULL DEFAULT 0 CHECK (token_version >= 0),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_users_email UNIQUE (email)
);

-- ---------------------------------------------------------------------------
-- embedding_profiles: immutable identity of an embedding configuration
-- ---------------------------------------------------------------------------
CREATE TABLE embedding_profiles (
    id                             BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    provider                       VARCHAR(50)  NOT NULL,
    model_name                     VARCHAR(200) NOT NULL,
    model_revision                 VARCHAR(200),         -- digest; NULL when the provider exposes none
    dimensions                     INT          NOT NULL CHECK (dimensions > 0),
    document_prefix                VARCHAR(100),         -- NULL = no prefix
    document_preprocessing_version VARCHAR(50)  NOT NULL,
    query_prefix                   VARCHAR(100),
    query_preprocessing_version    VARCHAR(50)  NOT NULL,
    created_at                     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_embedding_profiles_identity UNIQUE NULLS NOT DISTINCT
        (provider, model_name, model_revision, dimensions,
         document_prefix, document_preprocessing_version, query_prefix, query_preprocessing_version)
);

-- ---------------------------------------------------------------------------
-- documents
-- ---------------------------------------------------------------------------
CREATE TABLE documents (
    id                       UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                  UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    original_filename        VARCHAR(255) NOT NULL,
    storage_key              VARCHAR(255) NOT NULL,
    content_type             VARCHAR(100) NOT NULL,
    size_bytes               BIGINT       NOT NULL CHECK (size_bytes > 0),
    content_hash             CHAR(64)     NOT NULL,     -- SHA-256 hex
    status                   VARCHAR(20)  NOT NULL
                             CHECK (status IN ('UPLOADED', 'PROCESSING', 'COMPLETED', 'FAILED')),
    page_count               INT          CHECK (page_count >= 0),
    chunk_count              INT          CHECK (chunk_count >= 0),
    embedding_profile_id     BIGINT       REFERENCES embedding_profiles (id),   -- set when COMPLETED
    failure_reason           VARCHAR(500),
    processing_attempt_id    UUID,                      -- fencing token of the current attempt
    processing_attempt_count INT          NOT NULL DEFAULT 0 CHECK (processing_attempt_count >= 0),
    processing_worker        VARCHAR(100),              -- instance id, diagnostics only
    lease_expires_at         TIMESTAMPTZ,
    heartbeat_at             TIMESTAMPTZ,
    processing_started_at    TIMESTAMPTZ,
    processing_completed_at  TIMESTAMPTZ,
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_documents_storage_key UNIQUE (storage_key),
    CONSTRAINT uk_documents_user_hash   UNIQUE (user_id, content_hash),   -- duplicate prevention
    CONSTRAINT uk_documents_id_user     UNIQUE (id, user_id),             -- target of composite FK
    CONSTRAINT ck_documents_processing_lease CHECK (
        status <> 'PROCESSING' OR (processing_attempt_id IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CONSTRAINT ck_documents_completed_profile CHECK (
        status <> 'COMPLETED' OR embedding_profile_id IS NOT NULL)
);
CREATE INDEX idx_documents_user_created   ON documents (user_id, created_at DESC);
CREATE INDEX idx_documents_user_status    ON documents (user_id, status);
CREATE INDEX idx_documents_expired_lease  ON documents (lease_expires_at)
       WHERE status = 'PROCESSING';                                       -- recovery: expired leases
CREATE INDEX idx_documents_stale_uploaded ON documents (updated_at)
       WHERE status = 'UPLOADED';                                         -- recovery: never-claimed uploads
CREATE INDEX idx_documents_profile        ON documents (embedding_profile_id);  -- reindex detection

-- ---------------------------------------------------------------------------
-- document_chunks (append-only; no updated_at)
-- ---------------------------------------------------------------------------
CREATE TABLE document_chunks (
    id           BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id  UUID        NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    chunk_index  INT         NOT NULL CHECK (chunk_index >= 0),
    content      TEXT        NOT NULL,
    page_start   INT         NOT NULL CHECK (page_start >= 1),
    page_end     INT         NOT NULL,
    char_count   INT         NOT NULL CHECK (char_count > 0),
    embedding    VECTOR(768) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_chunks_document_index UNIQUE (document_id, chunk_index),
    CONSTRAINT ck_chunks_pages CHECK (page_end >= page_start)
);
CREATE INDEX idx_chunks_embedding_hnsw ON document_chunks
       USING hnsw (embedding vector_cosine_ops);
-- uk_chunks_document_index also serves lookups and deletes by document_id

-- ---------------------------------------------------------------------------
-- conversations
-- ---------------------------------------------------------------------------
CREATE TABLE conversations (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    document_id  UUID,                                  -- NULL = all of the user's documents
    title        VARCHAR(200) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- A conversation can only reference a document owned by the same user
    CONSTRAINT fk_conversations_document_owner FOREIGN KEY (document_id, user_id)
        REFERENCES documents (id, user_id) ON DELETE CASCADE
);
CREATE INDEX idx_conversations_user_updated ON conversations (user_id, updated_at DESC);
CREATE INDEX idx_conversations_document     ON conversations (document_id);

-- ---------------------------------------------------------------------------
-- chat_messages (append-only; no updated_at)
-- ---------------------------------------------------------------------------
CREATE TABLE chat_messages (
    id               UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id  UUID        NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    role             VARCHAR(20) NOT NULL CHECK (role IN ('USER', 'ASSISTANT')),
    content          TEXT        NOT NULL,
    answer_found     BOOLEAN,                 -- assistant messages only
    sources          JSONB,                   -- snapshot of validated citations (assistant only)
    model            VARCHAR(100),
    latency_ms       INT         CHECK (latency_ms >= 0),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_messages_conversation_created ON chat_messages (conversation_id, created_at);
