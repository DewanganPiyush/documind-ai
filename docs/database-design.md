# DocuMind AI - Database Design

> Approved on 24 Dec 2026 (Phase 1, revision 5). Open questions Q1-Q7 were resolved with the recommended defaults; springdoc 3.2.1 was selected.
> Section numbers such as §4.6 refer to the approved Phase 1 design, preserved unchanged in [phase-1-design.md](phase-1-design.md).

## 5. Database Design

### 5.1 ER Diagram

```mermaid
erDiagram
    USERS ||--o{ DOCUMENTS : owns
    USERS ||--o{ CONVERSATIONS : owns
    EMBEDDING_PROFILES |o--o{ DOCUMENTS : "embedded with"
    DOCUMENTS ||--o{ DOCUMENT_CHUNKS : "split into"
    DOCUMENTS |o--o{ CONVERSATIONS : "optionally scopes"
    CONVERSATIONS ||--o{ CHAT_MESSAGES : contains

    USERS {
        uuid id PK
        varchar email UK
        varchar password_hash
        varchar full_name
        varchar role
        boolean enabled
        int token_version
        timestamptz created_at
        timestamptz updated_at
    }
    DOCUMENTS {
        uuid id PK
        uuid user_id FK
        varchar original_filename
        varchar storage_key UK
        bigint size_bytes
        char content_hash
        varchar status
        int page_count
        int chunk_count
        bigint embedding_profile_id FK
        varchar failure_reason
        uuid processing_attempt_id
        int processing_attempt_count
        timestamptz lease_expires_at
        timestamptz heartbeat_at
        timestamptz processing_started_at
        timestamptz processing_completed_at
        timestamptz created_at
        timestamptz updated_at
    }
    DOCUMENT_CHUNKS {
        bigint id PK
        uuid document_id FK
        int chunk_index
        text content
        int page_start
        int page_end
        int char_count
        vector embedding
        timestamptz created_at
    }
    CONVERSATIONS {
        uuid id PK
        uuid user_id FK
        uuid document_id FK
        varchar title
        timestamptz created_at
        timestamptz updated_at
    }
    EMBEDDING_PROFILES {
        bigint id PK
        varchar provider
        varchar model_name
        varchar model_revision
        int dimensions
        varchar document_prefix
        varchar document_preprocessing_version
        varchar query_prefix
        varchar query_preprocessing_version
        timestamptz created_at
    }
    CHAT_MESSAGES {
        uuid id PK
        uuid conversation_id FK
        varchar role
        text content
        boolean answer_found
        jsonb sources
        varchar model
        int latency_ms
        timestamptz created_at
    }
```

### 5.2 SQL Schema (planned Flyway `V1__init_schema.sql`)

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE users (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    email          VARCHAR(255) NOT NULL,              -- stored lower-cased by the app
    password_hash  VARCHAR(100) NOT NULL,
    full_name      VARCHAR(100) NOT NULL,
    role           VARCHAR(20)  NOT NULL DEFAULT 'USER' CHECK (role IN ('USER','ADMIN')),
    enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    token_version  INT          NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_users_email UNIQUE (email)
);

CREATE TABLE embedding_profiles (                       -- immutable reference data (§4.6.1)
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

CREATE TABLE documents (
    id                      UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                 UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    original_filename       VARCHAR(255) NOT NULL,
    storage_key             VARCHAR(255) NOT NULL,
    content_type            VARCHAR(100) NOT NULL,
    size_bytes              BIGINT       NOT NULL CHECK (size_bytes > 0),
    content_hash            CHAR(64)     NOT NULL,     -- SHA-256 hex
    status                  VARCHAR(20)  NOT NULL
                            CHECK (status IN ('UPLOADED','PROCESSING','COMPLETED','FAILED')),
    page_count              INT          CHECK (page_count >= 0),
    chunk_count             INT          CHECK (chunk_count >= 0),
    embedding_profile_id    BIGINT REFERENCES embedding_profiles(id),  -- set when COMPLETED
    failure_reason          VARCHAR(500),
    processing_attempt_id   UUID,                  -- fencing token of the current attempt
    processing_attempt_count INT         NOT NULL DEFAULT 0 CHECK (processing_attempt_count >= 0),
    processing_worker       VARCHAR(100),          -- instance id, diagnostics only
    lease_expires_at        TIMESTAMPTZ,
    heartbeat_at            TIMESTAMPTZ,
    processing_started_at   TIMESTAMPTZ,
    processing_completed_at TIMESTAMPTZ,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uk_documents_storage_key UNIQUE (storage_key),
    CONSTRAINT uk_documents_user_hash   UNIQUE (user_id, content_hash),  -- duplicate prevention
    CONSTRAINT uk_documents_id_user     UNIQUE (id, user_id),            -- target of composite FK
    CONSTRAINT ck_documents_processing_lease CHECK (
        status <> 'PROCESSING' OR (processing_attempt_id IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CONSTRAINT ck_documents_completed_profile CHECK (
        status <> 'COMPLETED' OR embedding_profile_id IS NOT NULL)
);
CREATE INDEX idx_documents_user_created ON documents (user_id, created_at DESC);
CREATE INDEX idx_documents_user_status  ON documents (user_id, status);
CREATE INDEX idx_documents_expired_lease  ON documents (lease_expires_at)
       WHERE status = 'PROCESSING';                                      -- recovery: expired leases
CREATE INDEX idx_documents_stale_uploaded ON documents (updated_at)
       WHERE status = 'UPLOADED';                                        -- recovery: never-claimed uploads
CREATE INDEX idx_documents_profile        ON documents (embedding_profile_id); -- reindex detection

CREATE TABLE document_chunks (
    id           BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id  UUID        NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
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
-- uk_chunks_document_index also serves lookups/deletes by document_id

CREATE TABLE conversations (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    document_id  UUID,                                  -- NULL = all of the user's documents
    title        VARCHAR(200) NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- DB-level guarantee: a conversation can only reference a document owned by the same user
    CONSTRAINT fk_conversations_document_owner FOREIGN KEY (document_id, user_id)
        REFERENCES documents (id, user_id) ON DELETE CASCADE
);
CREATE INDEX idx_conversations_user_updated ON conversations (user_id, updated_at DESC);
CREATE INDEX idx_conversations_document     ON conversations (document_id);

CREATE TABLE chat_messages (
    id               UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id  UUID        NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    role             VARCHAR(20) NOT NULL CHECK (role IN ('USER','ASSISTANT')),
    content          TEXT        NOT NULL,
    answer_found     BOOLEAN,                 -- assistant messages only
    sources          JSONB,                   -- snapshot of citations (assistant only)
    model            VARCHAR(100),
    latency_ms       INT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_messages_conversation_created ON chat_messages (conversation_id, created_at);
```

### 5.3 Relationship Explanation

| Relationship | Type | On delete | Reasoning |
|--------------|------|-----------|-----------|
| users → documents | 1:N | CASCADE | Deleting a user removes all of their data (GDPR-friendly). |
| users → conversations | 1:N | CASCADE | Same. |
| embedding_profiles → documents | 1:N (optional) | RESTRICT | Profiles are immutable reference data, and a profile in use can't be deleted. |
| documents → document_chunks | 1:N | CASCADE | Chunks have no meaning without their document. A delete is a single statement. |
| documents → conversations (optional) | 1:N | CASCADE | A conversation about a deleted document can't be answered anymore. The UI warns before deleting. (Alternative in Q2.) |
| conversations → chat_messages | 1:N | CASCADE | Messages belong to exactly one conversation. |

### 5.4 Design Decisions Worth Defending

- **UUID PKs** for everything exposed through the API (so IDs can't be guessed or enumerated). **BIGINT identity** for `document_chunks`: never exposed, high volume, smaller indexes.
- **`sources` as JSONB snapshot, not a join table to chunks:** a citation records what the user was shown *at the time*, and it survives reprocessing or deletion of the document. It's read-only data that's always loaded together with the message.
- **No `updated_at` on `document_chunks` and `chat_messages`:** these rows are append-only and immutable, so an `updated_at` column would never change. This is a deliberate exception to the "created_at + updated_at everywhere" guideline.
- **Single `role` column instead of a roles table:** two fixed roles don't need many-to-many. A roles table is easy to add if requirements grow.
- **Status as `VARCHAR` + `CHECK`** (mapped with `@Enumerated(STRING)`) instead of a PG `ENUM`: adding a status is a simple migration.
- **`updated_at`** is maintained by Hibernate `@UpdateTimestamp` (one place, easy to test) rather than DB triggers. The native conditional `UPDATE`s in §3.3 bypass Hibernate, so each of them sets `updated_at = now()` explicitly.
- **Lease columns on `documents` instead of a separate `processing_jobs` table**: a document has at most one active attempt, so a 1:1 table would add a join for no benefit. Attempt history lives in logs and metrics. A jobs table becomes worthwhile if we ever need per-attempt history or several job types.
- **`embedding_profiles` lookup table instead of eight columns on `documents`**: the identity is stored once rather than repeated on every row. Reindex detection becomes a single null-safe FK comparison, and switching back to an old configuration restores its documents automatically. Like chunks and messages, profile rows are immutable, so there's no `updated_at`.

### 5.5 Indexing Strategy

| Index | Serves |
|-------|--------|
| `uk_users_email` | Login lookup, duplicate-registration check |
| `idx_documents_user_created` | Paged document list (newest first) for one user |
| `idx_documents_user_status` | Dashboard counts, status filter |
| `uk_documents_user_hash` | Duplicate detection at upload (and race-safe as a constraint) |
| `idx_documents_expired_lease` (partial) | Recovery finds expired leases among the few `PROCESSING` rows |
| `idx_documents_stale_uploaded` (partial) | Recovery finds uploads that were never claimed |
| `uk_embedding_profiles_identity` | Find-or-create of the active profile at startup; prevents duplicate profiles |
| `idx_documents_profile` | Counting and listing documents that need reindexing |
| `uk_documents_storage_key` | The storage reconciler's batch lookups (`storage_key = ANY(...)`) |
| `uk_chunks_document_index` | Delete or reprocess by document, ordered chunk reads, document-scoped search |
| `idx_chunks_embedding_hnsw` | Approximate nearest-neighbour cosine search |
| `idx_conversations_user_updated` | Conversation history and "recent conversations" |
| `idx_messages_conversation_created` | Chronological message paging |
