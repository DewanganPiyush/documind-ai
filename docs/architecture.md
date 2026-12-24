# DocuMind AI - Architecture

> Approved on 24 Dec 2026 (Phase 1, revision 5). Open questions Q1-Q7 were resolved with the recommended defaults; springdoc 3.2.1 was selected.
> Section numbers such as §4.6 refer to the approved Phase 1 design, preserved unchanged in [phase-1-design.md](phase-1-design.md).

## 0. Key Decisions at a Glance

| # | Decision | Recommendation | Why |
|---|----------|----------------|-----|
| D1 | Database | **PostgreSQL 17 + pgvector only** (drop MySQL) | One database for relational and vector data. FKs + cascades work across chunks and documents, there's only one thing to back up and run, and nothing in the requirements needs MySQL. |
| D2 | AI provider | **Spring AI**, with chat and embeddings configured **independently**. **Ollama is the v1 default for both.** OpenAI: chat + embeddings. Groq: optional chat only, via its OpenAI-compatible API. Google Gemini: chat + embeddings through the dedicated Spring AI Google GenAI integration (opt-in build profile). (§2.6) | No paid key needed for the demo or for tests. Providers are switched with environment variables, with no code changes. |
| D3 | Embedding dimension | **Fixed at 768** | `nomic-embed-text` (Ollama) returns 768 natively. OpenAI `text-embedding-3-*` and Gemini embeddings can be asked for 768 dims, so the schema stays the same across providers. |
| D4 | Vector storage | **Own `document_chunks` table** queried with native SQL (not Spring AI's `PgVectorStore`) | Real FKs to `documents`, cascade delete, page columns, an ownership filter you can see in the SQL, and simpler testing. Spring AI is still used for `EmbeddingModel` and `ChatClient`. |
| D5 | Async processing | `@Async` after commit + **processing attempt ID (fencing token)** + **time-limited lease renewed by worker heartbeats** + **every state change is a conditional `UPDATE`** + lease-based recovery job | Recovery can only take over an attempt whose lease has really expired. A worker whose lease has expired can't renew it or write results, and an older worker can never overwrite a newer attempt. Still no Kafka/Redis. (§3) |
| D6 | Schema management | **Flyway** migrations, `ddl-auto=validate` | The schema is versioned and reviewable, and Hibernate never changes the database silently. |
| D7 | Auth | Stateless JWT (HS256) signed and verified with **Spring Security's Nimbus-based `JwtEncoder`/`JwtDecoder`** (replaces jjwt), still checked by our own `OncePerRequestFilter`, with a **`token_version` DB check on every request** | Same flow as approved. The JWT library now comes from the Spring Security BOM, so its version can't drift. jjwt 0.13 is still tied to Jackson 2 (§2.4). Documented exactly in §2.5.1. |
| D8 | Error format | **RFC 9457 `ProblemDetail`** (built into Spring Framework 6+ / Boot 3+) with `errorCode`, `traceId`, `fieldErrors` | Industry standard, and every error has the same shape. |
| D9 | File storage | Local filesystem volume, random UUID file names, outside the web root | Simple and safe. Behind a `FileStorageService` interface, so S3 can be added later. |
| D10 | Conversation scope | A conversation is tied to **one document** or to **all of the user's documents** (`document_id` nullable) | Covers both use cases with no extra join table. See open question Q2. |
| D11 | Embedding compatibility | Fail-fast startup validation (DB column dims = configured dims = probed model output) + a versioned **embedding profile**: provider, model, revision/digest, dimensions, and the document and query preprocessing prefix + version. The profile is stored once in `embedding_profiles` and referenced by each document. Search only uses documents with the active profile, and comparisons are null-safe (`IS [NOT] DISTINCT FROM`). | Equal dimensions don't make two embedding setups compatible. Any change that affects compatibility creates a new profile, so existing documents are flagged for reindexing automatically. (§4.6) |
| D12 | Citation validation | The server parses `[n]` markers and accepts only numbers it actually supplied. Invalid markers are removed. An answer with no valid citation is treated as an abstention (strict policy). | The LLM can't invent source numbers, and sources are always resolved on the server. A valid number doesn't prove that the cited text supports the claim; that is measured separately in the evaluation (citation support). (§4.3.1) |
| D13 | RAG evaluation | Labelled dataset of 30 questions + an offline runner (`mvn -Peval`) measuring Recall@5, correctness, citation accuracy, abstention accuracy, average and P95 latency | Turns "it seems to work" into measured numbers, and drives threshold tuning. (§4.7) |
| D14 | Hardening | Actuator allowlist with deny-by-default, CSP on the SPA and the API, safe Markdown rendering, prompt-injection test suite | (§2.5, §8, §9.1) |
| D15 | File storage consistency | Write the file **before** the DB insert, and delete it **after** the DB delete commits. A compensating delete runs only when the insert has **definitely** failed. When the commit outcome is unknown, the row is first looked up on a fresh connection, and the file is kept unless the row is confirmed absent. Deletions get short in-process retries, and a scheduled **storage reconciler** (which never deletes when its DB lookups fail) retries failed deletions and detects orphan and missing files. | Any failure leaves at most an orphan file, which is detected and cleaned up automatically. A DB row never points to a file we deleted on purpose. No extra table or technology. (§3.6) |

---

## 1. Requirements Analysis

### 1.1 Functional Requirements

| Module | Requirements |
|--------|--------------|
| **Auth** | Register (name, email, password); log in and get a JWT; log out (invalidate tokens); view profile; change password; roles `USER` / `ADMIN`; users can only reach their own data. |
| **Documents** | Upload PDF (type, magic-byte and size checks); detect duplicates with a SHA-256 hash for each user; list (paged, filter by status); details; lightweight status check; delete (file + chunks); reprocess `FAILED` documents. |
| **Pipeline** | Asynchronous: validate → extract text page by page (PDFBox) → clean → chunk (configurable size and overlap, page numbers kept) → batch embeddings → store vectors → `COMPLETED`/`FAILED`, with a user-safe failure reason. |
| **RAG Q&A** | Validate question → embed → top-K cosine search limited to the user (and document) → similarity threshold → **skip the LLM when there's no relevant context** → templated prompt with numbered context → answer with citations `[n]` → return the sources (document, pages, snippet, score). |
| **Chat** | Create, list, get and delete conversations; post a question; save the user message and the AI answer with a snapshot of the sources; paged message history. |
| **Dashboard** | Total, completed, processing and failed document counts; total conversations; 5 most recent conversations. |
| **Frontend** | Login, Register, Dashboard, Documents, Upload, Chat, Conversation History, Profile. Responsive SaaS UI with loading, empty and error states. |

### 1.2 Non-Functional Requirements

| Category | Requirement |
|----------|-------------|
| **Security** | BCrypt passwords; JWT with expiry and issuer checks; secrets only in env vars; return 404 (not 403) for other users' resources so IDs can't be probed; UUID public IDs; no stack traces in responses; locked-down Actuator; CORS allow-list; basic prompt-injection hardening. |
| **Reliability** | No lost processing status (every failure path ends in `FAILED` with a reason); limited retries with exponential backoff for AI calls; timeouts on every outbound HTTP call; recovery of documents left in `UPLOADED`/`PROCESSING` after a crash; file storage kept consistent with the database (orphan files detected and cleaned up). |
| **Performance** | Upload returns `202` right away; processing runs in a bounded thread pool; embeddings are batched; HNSW vector index; B-tree indexes on every ownership and listing query; all lists are paged. No DB transaction stays open during slow AI calls. |
| **Maintainability** | Feature-based packages, Controller → Service → Repository, DTOs as Java `record`s, constructor injection, `@ConfigurationProperties` with validation, Flyway. |
| **Observability** | Structured logs with a `traceId` (MDC) on every request and in async jobs; logs for each pipeline stage with timings; Actuator health (DB + AI provider) and metrics. |
| **Testability** | AI models mocked in unit tests; Testcontainers (real pgvector) for repository and integration tests; **no paid API calls in CI**. |
| **Portability** | `docker compose up` brings up the full stack (DB, Ollama, backend, frontend). |

### 1.3 Assumptions & Explicit Limits (configurable)

- Max upload size **20 MB**, max **500 pages**, PDF only.
- Question length **3–1000 chars**.
- **Scanned or image-only PDFs aren't supported** (no OCR in v1). They end as `FAILED: "No extractable text"`.
- Password-protected PDFs end as `FAILED` with a clear reason.
- Answers are **synchronous** (no streaming in v1). On a CPU-only Ollama setup, an answer can take several seconds or more. I'll measure this in Phase 6 instead of guessing now.

### 1.4 Out of Scope for v1 (listed as Future Improvements)

OCR, streaming answers (SSE), refresh tokens, rate limiting, S3 storage, re-ranking, query rewriting for follow-up questions, multi-tenant organisations, Kafka or Redis.

---

## 2. Architecture

### 2.1 System Context & Deployment

```mermaid
flowchart LR
    U["User (Browser)"] -->|HTTPS| FE["Frontend: React + Vite (served by Nginx)"]
    FE -->|"/api/* reverse proxy"| BE["Backend: Spring Boot 4.2 (Java 21)"]
    BE -->|JDBC| PG[("PostgreSQL 17 + pgvector")]
    BE -->|"Spring AI (HTTP)"| AI{"AI Provider"}
    AI --> OL["Ollama: chat + embeddings (v1 default for both)"]
    AI --> OA["OpenAI: chat + embeddings"]
    AI --> GQ["Groq: chat only (OpenAI-compatible API)"]
    AI --> GG["Google Gemini: chat + embeddings (Spring AI Google GenAI, opt-in)"]
    BE -->|read/write| FS[("File storage volume")]
```

Nginx serves the React build **and** proxies `/api` to the backend. The browser therefore sees a single origin in Docker, so CORS isn't needed there. CORS is only enabled for the Vite dev server.

### 2.2 Backend Layers

```mermaid
flowchart TD
    C["Controllers (REST, DTO validation, no business logic)"] --> S["Services (business rules, transactions, ownership checks)"]
    S --> R["Repositories (Spring Data JPA + JdbcTemplate for vector SQL)"]
    S --> AIG["AI Gateway (Spring AI EmbeddingModel / ChatClient, retry, timeouts)"]
    S --> ST["FileStorageService (local disk)"]
    S --> PDF["PdfTextExtractor (PDFBox)"]
    S --> CH["TextChunker (pure Java, unit-testable)"]
    R --> DB[("PostgreSQL + pgvector")]
```

### 2.3 Backend Package Structure (feature-based)

```
com.documind
├── auth/          AuthController, AuthService, JwtService, JwtAuthenticationFilter, DTOs
├── user/          User entity, UserRepository, UserController (/users/me), UserService
├── document/      DocumentController, DocumentService, Document entity, DocumentRepository,
│                  storage/FileStorageService (+ LocalFileStorageService), UploadOutcomeVerifier,
│                  StorageReconciliationJob
├── ingestion/     DocumentProcessingService (pipeline), PdfTextExtractor, TextCleaner,
│                  TextChunker, ChunkRepository (JdbcTemplate),
│                  DocumentAttemptRepository (guarded UPDATEs), DocumentProcessingDispatcher,
│                  ProcessingRecoveryJob
├── rag/           RagService, VectorSearchRepository, PromptBuilder, CitationValidator,
│                  EmbeddingService, EmbeddingProfileService, EmbeddingCompatibilityValidator,
│                  AiProviderConfigValidator, prompts/*.st
├── chat/          ConversationController, ConversationService, entities, repositories
├── dashboard/     DashboardController, DashboardService
└── common/        config/ (Security, Async, OpenAPI, Properties), exception/ (GlobalExceptionHandler,
                   domain exceptions, ErrorCode), web/ (PageResponse, TraceIdFilter)
```

**Why feature-based packages?** Everything for one feature sits together. That's easier to explain and navigate than a single `controllers/` folder with 20 classes.

### 2.4 Dependency Compatibility Matrix (checked 23 Dec 2026)

**How I checked:** I read the published POMs on Maven Central and the npm registry directly, not blog posts. Boot's managed versions come from `spring-boot-dependencies-4.2.1.pom`, Spring AI's from the dependencies declared in its 2.1.1 POMs, springdoc's from its parent POM, and pgvector's from the Docker Hub tags. Anything marked *Phase 2 check* only counts as verified after `mvn verify` and a real application start.

**BOMs imported.** No hand-written version for anything a BOM manages.
1. `spring-boot-starter-parent:4.2.1` (parent, brings the Spring Boot BOM)
2. `org.springframework.ai:spring-ai-bom:2.1.1`
3. `org.springdoc:springdoc-openapi-bom:3.2.1`

The only explicit version property is `pdfbox.version=3.0.8`, because no BOM manages PDFBox.

**Backend**

| Component | Version | Managed by | Compatibility evidence |
|---|---|---|---|
| Java | 21 (local Corretto 21.0.10) | toolchain | Boot 4.x needs Java 17+. Enforced with `maven-enforcer-plugin` `requireJavaVersion [21,)`. |
| Maven | 3.9.9 (local) | toolchain | `requireMavenVersion` enforcer rule |
| **Spring Boot** | **4.2.1** | parent | Current latest release on Maven Central |
| Spring Framework | 7.1.1 | Boot BOM | |
| Spring Security (+ `spring-security-oauth2-jose`, Nimbus) | 7.2.1 | Boot BOM | `oauth2-jose:7.2.1` present. Nimbus version comes from Spring Security. |
| Spring Data | 2026.1.1 | Boot BOM | |
| Hibernate ORM / Validator | 7.4.18.Final / 9.1.6.Final | Boot BOM | |
| Jackson | **3.1.9** (`tools.jackson`) | Boot BOM | Jackson 2.21.9 is also managed for older libraries. Our own code uses Jackson 3 only. |
| Tomcat / HikariCP | 11.0.30 / 7.1.0 | Boot BOM | |
| Flyway + `flyway-database-postgresql` | 12.11.0 | Boot BOM | Boot 4 needs the separate `spring-boot-starter-flyway` (present at 4.2.1) |
| PostgreSQL JDBC | 42.7.15 | Boot BOM | |
| Micrometer | 1.18.1 | Boot BOM | |
| **Spring AI** (`spring-ai-starter-model-ollama`, `-openai`; the Google GenAI starters only with `-Pgemini`, §2.6) | **2.1.1** | `spring-ai-bom` | Its POMs reference **Boot 4.2.1, Framework 7.1.1, Jackson 3.1.9, Micrometer 1.18.1**, an exact match. Retry goes through `spring-ai-retry` (Framework 7 core retry; `spring-retry` isn't needed or managed any more). |
| **springdoc-openapi** (`starter-webmvc-ui`) | **3.2.1** | `springdoc-openapi-bom` | Built against Boot **4.2.0** (same minor version, patch-compatible), Swagger Core 3.0.0, Swagger UI 5.35.1, Jackson 3. **Selected for the initial implementation (unchanged).** Newer published releases: 3.3.0 (12 Dec 2026) and 3.3.1 (23 Dec 2026); evidence in the note below. Neither has been evaluated for this project or is used. |
| Apache PDFBox | 3.0.8 | explicit property | Latest 3.0.x |
| JUnit Jupiter | 6.1.3 | Boot BOM | Use `@MockitoBean` (the old `@MockBean` was removed in Boot 4) |
| Mockito / AssertJ | 5.24.0 / 3.27.7 | Boot BOM | |
| Testcontainers (`testcontainers-postgresql`, `testcontainers-junit-jupiter`) | 2.0.5 | Boot BOM | Testcontainers 2 renamed the artifacts. Used with Boot's `@ServiceConnection`. |
| **PostgreSQL + pgvector** | **PG 17 + pgvector 1.0.0** | Docker tag `pgvector/pgvector:1.0.0-pg17` (pinned, not `pg17`) | Tag exists. pgvector 1.0 needs PG 15+, as does `UNIQUE NULLS NOT DISTINCT` (used in §5.2). HNSW iterative index scans are on by default in 1.0 (*Phase 2 check:* `SHOW hnsw.iterative_scan`). |

> [!NOTE]
> **springdoc release evidence (checked 24 Dec 2026).** On Maven Central, `maven-metadata.xml` for both `springdoc-openapi-starter-webmvc-ui` and `springdoc-openapi-bom` lists `<release>3.3.1</release>`. The 3.3.1 POM and jar both download (jar published 23 Dec 2026, 17:10 UTC). GitHub lists `v3.3.1` as a regular release (not pre-release, not draft) published 23 Dec 2026 at 17:15 UTC, after `v3.3.0` on 12 Dec 2026. Third-party index sites such as mvnrepository.com often lag Maven Central by several days, which can make 3.3.0 look like the newest version. **None of this changes the selection: 3.2.1.**

Boot 4 starter names, all confirmed at 4.2.1: `spring-boot-starter-webmvc` (renamed from `-web`), `-security`, `-data-jpa`, `-validation`, `-actuator`, `-flyway`. Boot 4 also has a test starter per technology: `-webmvc-test`, `-security-test`, `-data-jpa-test`, plus `spring-boot-testcontainers`.

**Deliberately not used**
- **pgvector Java client (`com.pgvector:pgvector`):** it's still at 0.1.6, and there is no 1.x. The "1.x" release is the **database extension**, which I'm pinning. Vectors are bound with `CAST(? AS vector)` through `JdbcTemplate` (approved D4), so no Java client is needed.
- **`hibernate-vector` 7.4.18:** available and compatible, but not needed with D4.
- **jjwt 0.13.0:** `jjwt-jackson` depends on **Jackson 2** (`com.fasterxml.jackson.core:jackson-databind`), and jjwt isn't in any BOM. Spring Security's Nimbus-based encoder and decoder avoid both problems. *Alternative:* jjwt with `jjwt-gson`.

**Frontend** (npm registry, latest versions checked against your Node 22.14 and the tooling's peer ranges)

| Package | Version | Note |
|---|---|---|
| Node | 22.14 local; `node:24-alpine` (Active LTS) in Docker | |
| React / React DOM | 19.3.1 | |
| TypeScript | **6.0.3** (not 7.1.2) | `typescript-eslint` 8.77 only supports TS < 6.1. TS 7 (native compiler) isn't supported by the lint tooling yet. |
| Vite / `@vitejs/plugin-react` | 8.4.5 / 6.4.0 | Need Node ≥ 22.12 ✓ |
| Tailwind CSS / `@tailwindcss/vite` | 4.3.5 | Peer `vite ^8` ✓ |
| React Router | **7.18.8** (not 8.5.5) | 8.x needs Node ≥ 22.22, and your local Node is 22.14 (Q5) |
| Axios | 1.23.0 | |
| react-markdown | 10.1.0 | Safe rendering (§8) |
| Vitest / Testing Library / jsdom | 5.1.2 / 16.3.3 / **27.4.0** | jsdom 31 needs Node ≥ 22.22.2 |
| lucide-react / `@fontsource-variable/inter` | 1.96.0 / 5.3.2 | Self-hosted font, so the CSP needs no external font origin |

> [!WARNING]
> **Compatibility issues found, to fix and verify in Phase 2:**
> 1. **Duplicate Swagger annotation classes.** Spring AI 2.1.1 brings in `io.swagger.core.v3:swagger-annotations-jakarta:2.2.38`, and springdoc 3.2.1 brings in `io.swagger.core.v3:swagger-annotations:3.0.0`. The artifact IDs differ but the Java packages are the same, so Maven's conflict resolution won't catch it. **Fix:** exclude `swagger-annotations-jakarta` from the Spring AI starters. That jar only serves Spring AI's tool-calling schema generation, which we don't use. **Guard:** the enforcer rule `banDuplicateClasses` fails the build if it comes back.
> 2. **WebFlux on the classpath:** the Spring AI starters pull in `spring-boot-starter-webclient`. Boot still picks Servlet MVC when both are present, which I'll confirm at startup.
> 3. **JSONB with Jackson 3:** I'll check that Hibernate 7.4 maps `chat_messages.sources` with `@JdbcTypeCode(SqlTypes.JSON)`. The fallback is a small `AttributeConverter` using Boot's Jackson 3 `JsonMapper`.
> 4. **Spring AI property names** were confirmed in the 2.1.1 autoconfigure jars: the selection keys (`spring.ai.model.chat`, `spring.ai.model.embedding`, and `spring.ai.model.embedding.text` for Google GenAI), the separate OpenAI chat and embedding keys, and `spring.ai.retry.*` (§2.6). What Phase 2 still has to check is *runtime* behaviour: that providers which aren't selected start without API keys, and the Groq base URL.

> [!NOTE]
> **Why our own filter instead of the resource-server auto-configuration?** We take only `spring-security-oauth2-jose` (the encoder and decoder), not the resource-server filter chain. Our `OncePerRequestFilter` stays, because it also does the `token_version` database check (§2.5.1), and you can explain it line by line in an interview.

### 2.5 Security Architecture

```mermaid
sequenceDiagram
    participant B as Browser
    participant F as JwtAuthenticationFilter
    participant S as SecurityContext
    participant C as Controller/Service
    B->>F: Request + Authorization: Bearer <jwt>
    F->>F: Verify signature, expiry, issuer
    F->>F: Load user and compare JWT "ver" claim with users.token_version
    alt valid
        F->>S: Set Authentication (userId, role)
        S->>C: Proceed. Service queries ALWAYS filter by userId
    else invalid / revoked
        F-->>B: 401 ProblemDetail (TOKEN_INVALID)
    end
```

- **Ownership:** every repository method takes the user ID as a parameter (`findByIdAndUserId`). There is no endpoint that loads a resource by ID alone. Another user's resource returns **404**, so attackers can't tell which IDs exist.
- **Defence in depth:** a composite FK makes sure a conversation can only point to a document owned by the same user (see §5).
- **Logout / token invalidation:** the JWT carries `ver = users.token_version`. Logout or a password change increments the version, so every token issued earlier is rejected immediately.
  - *Trade-off:* logout signs the user out on every device. *Alternative:* a `jti` denylist table, which allows logging out one session but needs a cleanup job and an extra table. I recommend `token_version` for v1.
- **Roles:** `USER` (default) and `ADMIN`. ADMIN can reach `/actuator/**` beyond health and the admin-only metrics. **Admins can't read users' documents.** That's a privacy decision, which you can mention in interviews.
- **CSRF disabled**, because there are no cookie sessions (Bearer tokens only). Sessions are `STATELESS`.
- **Frontend token storage:** in memory, mirrored to `sessionStorage` (cleared when the tab closes). The XSS risk is reduced by a 60-minute expiry, the CSP (§2.5.3) and safe rendering (§8). *Alternative:* an httpOnly cookie, which needs CSRF handling. I recommend the in-memory approach for v1.

#### 2.5.1 JWT and the Token-Version Database Check

| Step | What happens |
|------|--------------|
| **Issue** (login) | Claims: `sub` = user ID, `ver` = `users.token_version`, `iat`, `exp` = `iat` + 60 min, `iss` = `documind`, `jti` (random, used only to correlate logs). HS256 with a key of at least 256 bits from `JWT_SECRET`. The app won't start if the key is missing or too short. **No role claim is trusted.** |
| **Verify** (every request) | `NimbusJwtDecoder.withSecretKey(key).macAlgorithm(HS256)`. The algorithm is **pinned**, so `alg=none` and algorithm-confusion tokens are rejected. Validators: `exp`/`nbf` with 30 s clock skew, plus issuer. |
| **DB check** (every request) | `SELECT id, email, role, enabled, token_version FROM users WHERE id = ?`, a single primary-key lookup. Returns **401 `TOKEN_REVOKED`** if the user is missing, disabled, or `ver ≠ token_version`. Authorities come from the **DB `role`**, so disabling or demoting a user takes effect on their next request. |
| **Revoke** | Logout: `UPDATE users SET token_version = token_version + 1 WHERE id = ?` (an atomic increment, so there's no read-modify-write race). Password change: the new hash and the increment go in **the same transaction**, and the user has to log in again. |
| **Cost / trade-off** | One indexed PK query per authenticated request. It isn't cached in v1, so revocation is **immediate**. To scale later, a small Caffeine cache with a 30 s TTL would delay revocation by up to 30 s. A request already in flight when the user logs out may still complete, which is acceptable. |
| **Tests** | Valid, expired, bad signature, `alg=none`, wrong issuer, `ver` mismatch after logout, disabled user, deleted user. |

#### 2.5.2 Actuator Endpoint Allowlist

- `management.endpoints.web.exposure.include=health,info,metrics`. This is an explicit allowlist, never `*`. `env`, `heapdump`, `configprops`, `beans`, `loggers`, `threaddump` and `mappings` aren't exposed; `heapdump` and `env` could leak `JWT_SECRET` and API keys.
- `management.endpoint.health.show-details=when-authorized` (ADMIN only). Health probes are enabled (`/actuator/health/liveness`, `/actuator/health/readiness`) for Docker health checks. `management.info.env.enabled=false`.
- **The security chain doesn't depend on the exposure setting** (defence in depth):
  - `permitAll` for `/actuator/health`, `/actuator/health/liveness` and `/actuator/health/readiness`.
  - `hasRole('ADMIN')` for `/actuator/info` and `/actuator/metrics/**`.
  - **`denyAll` for any other `/actuator/**`**.

  So even if someone misconfigures the exposure property later, no extra endpoint opens up.
- Tested with MockMvc for every non-allowlisted endpoint.

#### 2.5.3 Content Security Policy and Security Headers

| Served by | Policy |
|-----------|--------|
| SPA (Nginx, production image) | `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'` |
| API JSON (Spring Security headers) | `default-src 'none'; frame-ancestors 'none'` |
| Swagger UI (`/swagger-ui/**` only) | A separate, looser policy: `default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'`. Swagger can be switched off with `SWAGGER_ENABLED=false` for production. |

Also set: `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`, `Permissions-Policy: camera=(), microphone=(), geolocation=()`. HSTS is only sent over HTTPS, so not on localhost.

**Why the SPA needs no `'unsafe-inline'`:** the Vite production build emits external JS and CSS files, Tailwind compiles to a stylesheet, fonts are self-hosted, and React `style` props are applied through the CSSOM, which `style-src` doesn't block. The Vite dev server is exempt (hot reload needs inline scripts). The CSP is enforced in the Nginx image and verified in Phase 4: no console violations, and a `curl -I` header check.

#### 2.5.4 Prompt-Injection Threat Model

Prompt injection can't be fully prevented with today's LLMs, so the design **limits what it can do**:
- The LLM has **no tools, no database access and no ability to fetch URLs**. It only receives text the user is already allowed to see.
- Retrieval filters by `user_id` in SQL, so text injected into user B's document can never reach user A's prompt.
- Sources are resolved on the server, and citations are validated (§4.3.1).
- Output is rendered as a safe Markdown subset with **no HTML, no images and no clickable links**. That blocks image-beacon data exfiltration.
- Retrieved chunks are wrapped in delimiters. Delimiter-like text inside a chunk (`<context>`, `</context>`, `<chunk`) is neutralised before the prompt is built.
- A **canary string** in the system prompt lets tests detect system-prompt leaks.

**Worst case:** a user gets a wrong answer about **their own** malicious document. Test cases are in §9.1.

### 2.6 AI Provider Capabilities and Configuration

Chat and embeddings are configured **independently**. In v1, **Ollama is the default for both**.

| Provider | Chat | Embeddings | Spring AI integration | In the v1 default build? |
|---|---|---|---|---|
| **Ollama** (default) | ✅ | ✅ | `spring-ai-starter-model-ollama` | Yes |
| **OpenAI** | ✅ | ✅ | `spring-ai-starter-model-openai` | Yes |
| **Groq** | ✅ optional | ❌ **Not assumed**; rejected at startup | Reuses the OpenAI starter against Groq's OpenAI-compatible API, with the chat-specific base URL and key | Yes (no extra dependency) |
| **Google Gemini** | ✅ | ✅ | **Dedicated** Spring AI Google GenAI integration: `spring-ai-starter-model-google-genai` (chat) and `spring-ai-starter-model-google-genai-embedding` (embeddings). Not through an OpenAI-compatible endpoint. | **No**: opt-in Maven profile `-Pgemini` |

**Why Gemini is opt-in:** the Google GenAI starters bring in the Google GenAI SDK and its transitive dependencies. Keeping them out of the default build avoids dependencies v1 doesn't use. Building with `-Pgemini` (in Docker: build argument `MAVEN_PROFILES=gemini`) adds them. Nothing else in the architecture changes.

**How the settings map to Spring AI** (property names confirmed in the 2.1.1 autoconfigure jars):

| Setting | Value | Spring AI selection | Connection settings |
|---|---|---|---|
| `AI_CHAT_PROVIDER` | `ollama` *(default)* | `spring.ai.model.chat=ollama` | `spring.ai.ollama.base-url`, `spring.ai.ollama.chat.options.model`, `spring.ai.ollama.chat.options.num-ctx` |
| | `openai` | `spring.ai.model.chat=openai` | `spring.ai.openai.chat.base-url`, `spring.ai.openai.chat.api-key`, `spring.ai.openai.chat.options.model` |
| | `groq` | `spring.ai.model.chat=openai` | The same **chat-specific** keys, pointed at Groq: base URL `https://api.groq.com/openai`, `GROQ_API_KEY`, `GROQ_CHAT_MODEL` |
| | `google-genai` | `spring.ai.model.chat=google-genai` | `spring.ai.google.genai.api-key`, `spring.ai.google.genai.chat.options.model` |
| `AI_EMBEDDING_PROVIDER` | `ollama` *(default)* | `spring.ai.model.embedding=ollama` | `spring.ai.ollama.embedding.options.model` |
| | `openai` | `spring.ai.model.embedding=openai` | `spring.ai.openai.embedding.base-url`, `spring.ai.openai.embedding.api-key`, `spring.ai.openai.embedding.options.model`, `spring.ai.openai.embedding.options.dimensions=768` |
| | `google-genai` | `spring.ai.model.embedding.text=google-genai` **and** `spring.ai.model.embedding=none` | `spring.ai.google.genai.embedding.api-key`, `spring.ai.google.genai.embedding.text.options.model`, `spring.ai.google.genai.embedding.text.options.dimensions=768` |

Details worth knowing:
- **Groq and OpenAI can be combined.** Groq uses the OpenAI starter's *chat-specific* base URL and key, while OpenAI embeddings use the *embedding-specific* ones, so Groq chat + OpenAI embeddings don't conflict. Groq chat + Ollama embeddings is the cheapest cloud-assisted setup.
- **The Gemini embedding selector is a different key** (`spring.ai.model.embedding.text`). That's why `spring.ai.model.embedding=none` must also be set, so the Ollama and OpenAI embedding auto-configurations stay off. This is easy to get wrong, so the validator checks it.
- Each value maps to one small provider-specific config file (`application-chat-<provider>.yml`, `application-embedding-<provider>.yml`). No provider settings live in Java code.
- Cloud model names have **no defaults** (`GROQ_CHAT_MODEL`, `OPENAI_*_MODEL`, `GEMINI_*_MODEL`), because providers change their model lists. Startup fails if a required one is missing.
- Embedding dimensions stay **768** for every embedding provider, since OpenAI and Gemini both accept a dimensions option. The schema therefore stays the same, and the startup probe (§4.6, L2) checks the real output.

**Startup validation** (`AiProviderConfigValidator`, fail-fast, runs before the embedding probe):
- `AI_CHAT_PROVIDER` must be one of `ollama`, `openai`, `groq`, `google-genai`, and `AI_EMBEDDING_PROVIDER` one of `ollama`, `openai`, `google-genai`.
- `AI_EMBEDDING_PROVIDER=groq` fails with: "Groq is configured as a chat-only provider in DocuMind; use ollama, openai or google-genai for embeddings."
- `google-genai` in a build without the `gemini` profile (Google GenAI classes absent) fails with instructions to rebuild with `-Pgemini`.
- A missing API key or model name for the selected provider fails startup and names the missing variable (its value is never logged).
- After auto-configuration, exactly one `ChatModel` bean and one `EmbeddingModel` bean must exist.

**Effect on the rest of the design:** the provider name is the `provider` field of the embedding profile (§4.6.1), so switching embedding providers flags documents for reindexing automatically. Switching the **chat** provider never requires reindexing. The AI health indicator reports the chat and embedding providers separately.

---

## 3. Document Processing Pipeline

### 3.1 Upload → Processing Sequence

```mermaid
sequenceDiagram
    participant FE as Frontend
    participant DC as DocumentController
    participant DS as DocumentService
    participant DB as PostgreSQL
    participant W as DocumentProcessingService (@Async)
    participant AI as EmbeddingModel
    FE->>DC: POST /documents/upload (multipart)
    DC->>DS: upload(userId, file)
    DS->>DS: Validate size, extension, MIME, %PDF- magic bytes. Compute SHA-256
    DS->>DB: Duplicate check (user_id, content_hash)
    DS->>DS: Atomic move of the temp file to files/{uuid}.pdf
    DS->>DB: INSERT documents (status=UPLOADED). Definite failure deletes the file; unknown commit outcome is verified first (§3.6.1)
    DS-->>FE: 202 Accepted + document (status UPLOADED)
    Note over DS,W: After the transaction commits: DocumentUploadedEvent
    W->>DB: CLAIM: status=PROCESSING, attempt_id=A, lease=now()+5m WHERE status='UPLOADED'
    alt 0 rows updated
        W->>W: Another worker owns it, so exit quietly
    end
    loop each stage, page batch and embedding batch
        W->>AI: Extract / chunk / embed (no DB transaction open, every AI call has a timeout)
        W->>DB: HEARTBEAT: renew lease WHERE attempt_id=A AND lease not yet expired
        alt 0 rows updated, lease lost
            W->>W: Abort and write nothing
        end
    end
    W->>DB: TX: COMPLETE WHERE attempt_id=A AND lease not yet expired (guard first), then replace chunks
    alt any failure
        W->>DB: FAIL WHERE attempt_id=A AND lease not yet expired (user-safe reason)
    end
    Note over DB: RecoveryJob (every 60 s) only touches rows whose lease_expires_at is in the past
    FE->>DC: GET /documents/{id}/status (polls every 3 s)
```

### 3.2 Status State Machine

```mermaid
stateDiagram-v2
    [*] --> UPLOADED: upload accepted
    UPLOADED --> PROCESSING: atomic claim by worker
    PROCESSING --> COMPLETED: chunks + embeddings stored
    PROCESSING --> FAILED: extraction / AI / DB error
    PROCESSING --> UPLOADED: lease expired, attempts left (re-queued)
    PROCESSING --> FAILED: lease expired, attempts exhausted
    FAILED --> UPLOADED: POST /reprocess (attempt count reset)
    COMPLETED --> UPLOADED: POST /reprocess (only when reindexRequired)
    COMPLETED --> [*]
```

### 3.3 Processing Attempts, Leases and Fencing

**New columns on `documents`** (no new table, see §13): `processing_attempt_id` (UUID fencing token), `processing_attempt_count`, `processing_worker` (instance ID, for diagnostics), `lease_expires_at`, `heartbeat_at`. A CHECK constraint guarantees that a `PROCESSING` row always has an attempt ID and a lease.

**Every state change is one conditional `UPDATE`.** Nothing is read and then written back.

```sql
-- 1. CLAIM: the worker generates attempt ID A
UPDATE documents
SET    status = 'PROCESSING', processing_attempt_id = :attemptId,
       processing_attempt_count = processing_attempt_count + 1,
       processing_worker = :workerId, failure_reason = NULL,
       processing_started_at = now(), heartbeat_at = now(),
       lease_expires_at = now() + :lease, updated_at = now()
WHERE  id = :documentId AND status = 'UPLOADED';          -- 1 row = we own attempt A

-- 2. HEARTBEAT: at stage boundaries, every 25 pages, after each embedding batch (at most 1 per 15 s)
UPDATE documents
SET    heartbeat_at = now(), lease_expires_at = now() + :lease, updated_at = now()
WHERE  id = :documentId AND status = 'PROCESSING' AND processing_attempt_id = :attemptId
  AND  lease_expires_at > now();                  -- an expired lease can never be renewed
-- 0 rows = lease expired, recovered, re-claimed or deleted: throw LeaseLostException, write nothing

-- 3. COMPLETE: one transaction; this guarded UPDATE runs FIRST so it takes the row lock
UPDATE documents
SET    status = 'COMPLETED', page_count = :pages, chunk_count = :chunks,
       embedding_profile_id = :activeProfileId, processing_completed_at = now(),
       lease_expires_at = NULL, updated_at = now()
WHERE  id = :documentId AND status = 'PROCESSING' AND processing_attempt_id = :attemptId
  AND  lease_expires_at > now();                  -- results from an expired lease are discarded
-- 0 rows: roll back. 1 row: DELETE old chunks, batch INSERT new chunks, COMMIT

-- 4. FAIL
UPDATE documents
SET    status = 'FAILED', failure_reason = :safeReason, lease_expires_at = NULL, updated_at = now()
WHERE  id = :documentId AND status = 'PROCESSING' AND processing_attempt_id = :attemptId
  AND  lease_expires_at > now();
-- 0 rows: lease expired, or a newer attempt owns the document. Log and stop; recovery decides (re-queue or FAILED)

-- 5. RECOVER expired leases (RecoveryJob, every 60 s)
UPDATE documents
SET    status = CASE WHEN processing_attempt_count < :maxAttempts THEN 'UPLOADED' ELSE 'FAILED' END,
       failure_reason = CASE WHEN processing_attempt_count < :maxAttempts THEN NULL
                             ELSE 'Processing was interrupted repeatedly. Please retry.' END,
       processing_attempt_id = NULL, lease_expires_at = NULL, updated_at = now()
WHERE  status = 'PROCESSING' AND lease_expires_at < now()
RETURNING id, status;                -- re-queued IDs are submitted again (step 1 claims them)

-- 6. RE-SUBMIT uploads that were never claimed (executor rejected, or crash right after commit)
SELECT id FROM documents WHERE status = 'UPLOADED' AND updated_at < now() - interval '2 minutes';

-- 7. REPROCESS (user action) and DELETE (conditional, so they can't race a claim)
UPDATE documents SET status = 'UPLOADED', processing_attempt_count = 0, failure_reason = NULL, updated_at = now()
WHERE  id = :id AND user_id = :userId
  AND  (status = 'FAILED' OR (status = 'COMPLETED' AND embedding_profile_id IS DISTINCT FROM :activeProfileId));
DELETE FROM documents WHERE id = :id AND user_id = :userId AND status <> 'PROCESSING'
RETURNING storage_key;                            -- the file is deleted only after COMMIT (§3.6)
-- 0 rows: 404 if the document doesn't exist for this user, otherwise 409
```

**Why it's correct:**

1. **One owner per attempt.** Only CLAIM sets an attempt ID, and only from `UPLOADED`. Two concurrent claimers queue on the row lock. The second re-checks `WHERE status='UPLOADED'` after the first commits (PostgreSQL READ COMMITTED behaviour), matches 0 rows, and exits.
2. **Fencing.** Every worker write includes `AND processing_attempt_id = :mine AND status = 'PROCESSING'`. Once recovery re-queues a document or a new attempt claims it, the attempt ID has changed, so an older worker's heartbeat, completion or failure update matches **0 rows** and can't overwrite anything.
3. **Recovery can't fail an active task, and a worker with an expired lease can't act.** Recovery only touches rows with `lease_expires_at < now()`, and an active worker renews its lease more often than it expires. Heartbeat and recovery are both single-row atomic updates, serialised by the row lock and re-evaluated after the lock is released, so a lease that was just renewed is never recovered. **The reverse also holds:** heartbeat, completion and failure all require `lease_expires_at > now()`. Between the moment a lease expires and the next recovery run (up to 60 s), the old worker can't renew it, can't commit results and can't mark the document failed. Its next write matches 0 rows and it aborts. Ownership therefore depends only on time, not on whether the recovery job has run yet. (At the exact boundary instant neither side acts, and the next recovery run handles it.)
4. **Startup invariant.** `lease-duration` must be greater than the maximum possible gap between heartbeats, which is bounded by the embedding timeout × retry attempts + total backoff (e.g. 60 s × 3 + 6 s ≈ 3.1 min, against a 5 min lease). A bad configuration **fails startup**.
5. **One clock.** All lease times use the database's `now()`, never the JVM clock, so clock differences between instances don't matter. PostgreSQL's `now()` is the *transaction start* time. Every guarded statement is the first statement in its transaction (or runs alone in auto-commit), so `now()` equals the moment the guard is evaluated.
6. **Atomic completion.** The guarded status update and the chunk replacement commit together. Because the guard runs first and takes the row lock, a concurrent recovery or delete waits until commit and then sees `COMPLETED`.
7. **Hung workers.** An AI call can't hang past its timeout. A truly stuck thread stops heartbeating, its lease expires, a new attempt takes over, and any late writes from the stuck thread are fenced out. A hard limit (`max-processing-duration`, 30 min) makes a worker abort itself.
8. **Bounded retries.** An expired lease re-queues the document while `attempt_count < max-attempts` (3), then marks it `FAILED`. A manual reprocess resets the count.
9. **Safe with several instances, no ShedLock needed.** Every statement is conditional and idempotent, so two recovery jobs running at once can't do harm.

**Heartbeat design choice:** the worker sends a heartbeat when it makes progress. I rejected a separate heartbeat thread because it would keep a hung worker's lease alive forever. Progress-based heartbeats prove the work is actually advancing.

**Observability:** MDC carries `documentId` and `attemptId` on every log line. Micrometer counters: `documind.processing.{claimed,completed,failed,lease_lost,requeued,recovered_failed}`, plus a timer per pipeline stage.

### 3.4 Other Reliability Measures

| Problem | Solution |
|---------|----------|
| The async task starts before the upload transaction commits and can't see the row | Publish the event and handle it with `@TransactionalEventListener(phase = AFTER_COMMIT)`. |
| A user deletes a document while it's processing | Conditional delete (statement 7) returns `409 DOCUMENT_BUSY`. After a crash, the longest wait is one lease (5 min). |
| A long-running AI call holds a DB connection or transaction | Extraction and embedding run **outside** transactions. Only the short final write runs in a transaction. |
| Partial chunks stay behind after a failure | Chunks and `COMPLETED` are written in **one transaction**. Reprocessing deletes old chunks first, so it's idempotent. |
| The thread pool is full | Bounded `ThreadPoolTaskExecutor` (core 2, max 4, queue 50). A rejected task leaves the document `UPLOADED`, and the sweep picks it up later. |
| The error message leaks internals | `failure_reason` comes from a fixed set of user-safe messages. Full stack traces only go to the logs, with the `traceId`. |
| Large PDFs use too much memory | PDFBox `MemoryUsageSetting` with temp-file fallback, the page limit, and `try-with-resources` on `PDDocument`. |
| `\u0000` characters break PostgreSQL `TEXT` | The cleaner strips control characters. (A real gotcha with PDFs.) |

### 3.5 Text Cleaning & Chunking

**Cleaning** (one page at a time): normalise Unicode (NFKC), remove control and null characters, rejoin words hyphenated across lines (`employ-\nee` → `employee`), collapse whitespace while keeping paragraph breaks.

**Chunking**: a custom recursive splitter in plain Java (unit-testable, no AI dependency):

1. Join the cleaned pages into one stream and record the **character offset where each page starts**.
2. Split greedily up to `chunk-size` (default **1000 chars**, about 250 tokens). Split points are tried in this order: paragraph break → sentence end → whitespace → hard cut.
3. Each new chunk starts `chunk-overlap` (default **200 chars**) before the previous one ended, so a sentence on a boundary appears in both chunks.
4. A chunk's `page_start` and `page_end` come from its offsets, so a chunk crossing a page boundary is cited as "pages 4–5".
5. Rules: `overlap < size`, and chunks are never empty or whitespace-only.

*Why characters and not tokens?* Characters work the same for every provider and need no tokenizer dependency. Roughly 4 characters equal one token, which is close enough for budgeting the context.

**Embedding**: batches of 32 chunks per call. `documents.embedding_profile_id` records the exact embedding profile used (§4.6), so any later change that affects compatibility can be detected and the document re-embedded.

### 3.6 File Storage and Database Consistency

The PDF lives on disk and its metadata lives in PostgreSQL, so they can't share one transaction. For each operation the design picks an order such that **any failure leaves, at worst, an orphan file**. An orphan is harmless (it can't be reached through the API) and is cleaned up automatically. A DB row never points to a file we deleted on purpose.

| Operation | Order | Failure handling |
|-----------|-------|------------------|
| **Upload** | 1. Stream to `tmp/{uuid}.part` while computing SHA-256 and checking `%PDF-`. 2. Duplicate check. 3. Atomic move to `files/{storageKey}.pdf`. 4. DB insert in a short `TransactionTemplate` transaction, with an explicit flush so constraint errors surface *before* COMMIT. | If validation or the duplicate check fails, the temp file is deleted. If the insert **definitely** failed (an error before COMMIT was sent, e.g. a concurrent upload of the same file hitting `uk_documents_user_hash`, or no DB connection could be obtained), the stored file is deleted and the error is mapped (409 / 503). If the failure happened **during COMMIT**, the outcome is unknown and **§3.6.1 applies: verify first, never delete blindly**. If the JVM dies between steps 3 and 4, the file becomes an orphan and the reconciler removes it. |
| **Delete** | 1. Conditional `DELETE ... RETURNING storage_key` commits (chunks cascade). 2. **After commit** (`@TransactionalEventListener(AFTER_COMMIT)`, background executor), delete the file with up to 3 quick retries (0.5 s, 2 s, 5 s). | The API returns 204 as soon as the DB delete commits. If every retry fails (e.g. a Windows file lock or a permission error), the file is now an orphan and the reconciler retries it on every run. |
| **Processing** | Reads `files/{storageKey}.pdf` | A missing file ends as `FAILED: "Stored file is missing. Please upload again."` |
| **User deletion** | Rows are removed by FK cascade | The user's files become orphans and the reconciler removes them |

**Why the DB goes first on delete:** if we deleted the file first and the DB delete then failed, the user would still see a document whose file is gone. Failing in the other order only leaves an invisible orphan.

**Storage reconciler** (`StorageReconciliationJob`, `@Scheduled`, hourly by default and once at startup):
1. **Orphan files.** Walk `files/` with a directory stream in batches of 500 and run `SELECT storage_key FROM documents WHERE storage_key = ANY(:keys)`. A file with no row **and** a last-modified time older than the grace period (1 h) is deleted. The grace period protects uploads that are between step 3 and step 4.
2. **Stale temp files.** `tmp/*.part` files older than the grace period are deleted.
3. **Retry of failed deletions.** No separate mechanism is needed: a file whose deletion failed has no DB row, so step 1 retries it on every run until it succeeds. Each failure is logged at WARN and counted.
4. **Missing files (reverse check).** Documents whose file no longer exists are reported (WARN + metric) but not changed automatically. `COMPLETED` documents keep working for Q&A because their chunks are in the DB; reprocessing them fails with a clear message.
5. **Safety switch.** `STORAGE_ORPHAN_DELETE_ENABLED=false` turns the job into a report-only dry run.
6. **Safe with several instances.** Deletes are idempotent (`Files.deleteIfExists`), and the grace period prevents racing a live upload.
7. **Fails safe when the database can't be read**. A run has two phases: first it **collects** all orphan candidates, then it **deletes**. A file only becomes a candidate when a lookup query **completed successfully** and didn't return its key; a failed, timed-out or interrupted query is never read as "row absent". If any lookup or the directory listing fails, the run stops **before deleting anything**, logs a WARN and increments `documind.storage.reconcile.aborted`. The next run starts again from scratch.
8. **Mass-deletion guard**. If one run would delete more than 20 files **and** more than `STORAGE_ORPHAN_MAX_DELETE_RATIO` (default 50 %) of all stored files, it deletes nothing and logs an ERROR. That pattern usually means the app is connected to the wrong or an empty database, not that half the files really are orphans. Going ahead needs a deliberate operator action: raising the ratio for one run.

Metrics: `documind.storage.orphans.{found,deleted,delete_failed}`, `documind.storage.missing_files`, `documind.storage.delete_retries`.

**Security notes:** storage keys are server-generated UUIDs, never derived from the uploaded file name. The resolved path is checked to stay inside the storage root, so path traversal isn't possible. Until it's cleaned up, an orphan file can't be reached through the API (no row, random name, outside the web root). After a temporary deletion error, the file stays for at most one reconciler interval.

#### 3.6.1 Ambiguous Commit Outcome on Upload

**The problem.** PostgreSQL can commit the transaction and then lose the connection before the app receives the confirmation. The app sees an exception, but the row **exists**. Deleting the file at that point would leave a visible document with no PDF, which is exactly the inconsistency §3.6 is meant to prevent.

**Step 1: classify the failure.** Only an error raised *during COMMIT* is ambiguous.

| Where the error happened | Example | Outcome | Action |
|---|---|---|---|
| Getting a connection, or inside the transaction callback. The insert is flushed explicitly, so constraint errors surface here. | `CannotGetJdbcConnectionException`; unique violation (SQLState `23505`) | **Definitely not committed.** PostgreSQL only commits when it receives COMMIT. | Compensating delete right away |
| During COMMIT (the callback has finished and sets a `commitPhase` flag) | Connection-class SQLState `08xxx`, socket timeout, `TransactionSystemException` | **Unknown** | Verify (step 2) |

**Step 2: verify on a fresh connection.**
- When the insert transaction starts, the service records the database session's identity with one cheap query: `SELECT pg_backend_pid(), backend_start FROM pg_stat_activity WHERE pid = pg_backend_pid()`. The row's `storage_key` was generated before the insert, so it doubles as the lookup key.
- The verifier runs in a **new transaction** (a `REQUIRES_NEW` `TransactionTemplate`). HikariCP evicts connections that failed with connection-class errors, and the verifier also checks that its own `pg_backend_pid()` differs from the original session's.

```sql
SELECT EXISTS (SELECT 1 FROM documents WHERE storage_key = :storageKey)          AS row_exists,
       EXISTS (SELECT 1 FROM pg_stat_activity
               WHERE pid = :originalPid AND backend_start = :originalBackendStart
                 AND state IN ('active', 'idle in transaction'))                 AS original_tx_open;
```

| Result | Meaning | Action | API response |
|---|---|---|---|
| `row_exists` | It committed | **Keep the file.** Submit the processing task directly, because the after-commit event never fired. The stale-upload re-submit (§3.3, statement 6) is the backstop. | `202` with the document, as normal |
| No row, and the original session is gone or finished (`idle`, or `idle in transaction (aborted)`) | **Confirmed absent**: the old transaction ended without committing | **Compensating delete** | `503 UPLOAD_FAILED` (safe to retry) |
| No row, but the original transaction is still open | The COMMIT may still be in progress, so absence isn't proven yet | Re-check up to 3 times (1 s, 2 s, 4 s) | — |
| Database unreachable, or still undecided after the retries | **Unknown** | **Keep the file.** The reconciler settles it after the grace period: it finds the row and keeps the file, or finds no row and deletes it. Its lookups fail safe (§3.6, item 7). | `503 UPLOAD_OUTCOME_UNKNOWN`: "Check your documents list before uploading again." |

**Why check the original session?** A negative answer can only be trusted once the old transaction can no longer commit. If the COMMIT had reached the server and was still being processed, an immediate "row absent" could be wrong. Confirming that the original backend is gone or idle closes that race. Because the application uses a single database role, it can see its own sessions in `pg_stat_activity`. If that visibility were ever missing, the result would be *unknown*, which keeps the file: the safe direction.

**Retries are safe for the client.** Even after `UPLOAD_OUTCOME_UNKNOWN`, a retry can't create a duplicate. If the first attempt did commit, the retry hits `uk_documents_user_hash` and gets `409 DUPLICATE_DOCUMENT` with `existingDocumentId`.

**Undecided sessions are time-limited.** Application sessions run with `idle_in_transaction_session_timeout = 60s`, set through HikariCP's `connection-init-sql`. A half-open session therefore can't keep a transaction undecided for long. This matches the existing rule that no transaction stays open during slow work.

Metric: `documind.upload.commit_ambiguous{outcome=committed|absent|unknown}`.

---

## 7. Configuration & Environment Variables

All secrets come from env vars, a git-ignored `.env` file, and a committed `.env.example` with placeholders.

| Variable | Default | Purpose |
|----------|---------|---------|
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | — | PostgreSQL connection |
| `JWT_SECRET` | — (**required**, at least 256-bit, Base64) | Token signing. The app refuses to start without it. |
| `JWT_EXPIRATION_MINUTES` | 60 | Access-token lifetime |
| `AI_CHAT_PROVIDER` | `ollama` | `ollama`, `openai`, `groq` or `google-genai` (§2.6) |
| `AI_EMBEDDING_PROVIDER` | `ollama` | `ollama`, `openai` or `google-genai`. `groq` is rejected at startup (chat only). |
| `OLLAMA_BASE_URL` | `http://ollama:11434` | |
| `OLLAMA_CHAT_MODEL` / `OLLAMA_EMBEDDING_MODEL` | `llama3.2:3b` / `nomic-embed-text` | Small enough for CPU |
| `OPENAI_API_KEY` / `OPENAI_BASE_URL` | — / `https://api.openai.com` | OpenAI chat and/or embeddings |
| `OPENAI_CHAT_MODEL` / `OPENAI_EMBEDDING_MODEL` | — (required when used) | |
| `GROQ_API_KEY` / `GROQ_CHAT_MODEL` | — (required when `AI_CHAT_PROVIDER=groq`) | Base URL set in `application-chat-groq.yml` |
| `GEMINI_API_KEY` / `GEMINI_CHAT_MODEL` / `GEMINI_EMBEDDING_MODEL` | — (required when used) | Needs a `-Pgemini` build |
| `EMBEDDING_DIMENSIONS` | 768 | Must match the `VECTOR(768)` column. Checked at startup. |
| `RAG_TOP_K` / `RAG_SIMILARITY_THRESHOLD` | 5 / 0.55 | Retrieval tuning |
| `CHUNK_SIZE` / `CHUNK_OVERLAP` | 1000 / 200 | Chunking (validated: overlap < size) |
| `UPLOAD_MAX_FILE_SIZE` / `UPLOAD_MAX_PAGES` | 20MB / 500 | |
| `STORAGE_PATH` | `/data/documents` | Docker volume |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | Dev only |
| `PROCESSING_LEASE_DURATION` | 5m | Must be longer than the maximum gap between heartbeats (checked at startup) |
| `PROCESSING_HEARTBEAT_MIN_INTERVAL` | 15s | Heartbeat throttle |
| `PROCESSING_MAX_ATTEMPTS` | 3 | Automatic re-queues after an expired lease |
| `PROCESSING_MAX_DURATION` | 30m | Hard limit per attempt |
| `RAG_REQUIRE_CITATIONS` | true | Strict citation policy (§4.3.1) |
| `EMBEDDING_DOCUMENT_PREFIX` / `EMBEDDING_QUERY_PREFIX` | `search_document: ` / `search_query: ` for the nomic profile | Task prefixes; part of the embedding profile (§4.6.1) |
| `SWAGGER_ENABLED` | true | Set to `false` for a production deployment |
| `STORAGE_RECONCILE_INTERVAL` | 1h | How often the storage reconciler runs (it also runs once at startup) |
| `STORAGE_ORPHAN_GRACE_PERIOD` | 1h | Orphan and temp files younger than this are never deleted |
| `STORAGE_ORPHAN_DELETE_ENABLED` | true | `false` = report only (dry run) |
| `STORAGE_ORPHAN_MAX_DELETE_RATIO` | 0.5 | Mass-deletion guard: a run that would delete more than this share of files (and more than 20) deletes nothing |
| `DB_IDLE_IN_TX_TIMEOUT` | 60s | Applied to application sessions through HikariCP `connection-init-sql` (§3.6.1) |
| `ADMIN_EMAIL` / `ADMIN_PASSWORD` | unset | Optional: when both are set and no user with that email exists, one ADMIN is created at startup (same password rules as registration). An existing account is never changed, and the password is never logged. |

> [!IMPORTANT]
> **Embedding consistency rule:** documents and questions must be embedded by the **same model**. If you change the embedding model, existing documents have to be reprocessed. This is now **enforced**, not just documented: startup validation, the embedding-profile search filter and the `reindexRequired` flag (§4.6).

### Docker Compose Services

| Service | Image | Notes |
|---------|-------|-------|
| `postgres` | `pgvector/pgvector:1.0.0-pg17` (pinned tag) | Named volume, healthcheck |
| `ollama` | `ollama/ollama` | Named volume for models. A one-shot `ollama-init` pulls the models on first start. Needed whenever chat **or** embeddings use Ollama (the v1 default). It can be left out with a Compose profile only when both use cloud providers. |
| `backend` | Multi-stage: Maven build → `eclipse-temurin:21-jre`, **non-root user** | Waits for healthy Postgres **and** a completed `ollama-init` (the startup embedding probe needs the model). `restart: unless-stopped`. Volume for PDFs. |
| `frontend` | Multi-stage: `node:24-alpine` build → `nginx:alpine` | Serves the SPA with the CSP and security headers (§2.5.3), and proxies `/api` |

> [!WARNING]
> Ollama in Docker on Windows runs on **CPU**. Give Docker Desktop at least **8 GB RAM**. The first model download is about 2.5 GB. Answer latency will be measured, not promised.

---

## 8. Frontend Plan

| Route | Page | Key behaviour |
|-------|------|---------------|
| `/login`, `/register` | Auth | Client-side validation that mirrors the backend, server field errors shown inline |
| `/` | Dashboard | 4 stat cards + recent conversations + quick actions |
| `/documents` | Document Management | Table/cards with status badges, auto-polling while anything is processing, delete confirmation, reprocess button, "Chat with this document" |
| `/documents/upload` | Upload | Drag-and-drop, PDF and size checks before upload, progress bar, duplicate handling |
| `/chat`, `/chat/:conversationId` | AI Chat | Scope selector (one document or all), message bubbles, typing indicator, source chips with page numbers (expand to show the snippet), retry on error |
| `/conversations` | History | Paged list, open, delete |
| `/profile` | Profile | User info, change password, logout |

Structure: `src/api` (Axios instance + interceptors: attach token, global 401 → logout), `src/context/AuthContext`, `src/components/ui` (Button, Card, Badge, Modal, Spinner, EmptyState, Toast), `src/hooks` (`usePolling`), `src/types` (types that mirror the backend DTOs), `ProtectedRoute`. **Safe rendering of AI output**
- `react-markdown` with **raw HTML disabled** (no `rehype-raw`, so any HTML appears as literal text) and an `allowedElements` list: `p, br, strong, em, ul, ol, li, code, pre, blockquote`. **Links and images are not rendered**; `unwrapDisallowed` keeps their text. This blocks phishing links and image-beacon data exfiltration from injected document text.
- Citation markers `[n]` become chips on the client **only when `n` exists in that response's `sources`**. Anything else stays plain text.
- Snippets, file names and conversation titles are plain React text nodes, which React escapes automatically.
- The ESLint rule `react/no-danger` is set to **error**, so `dangerouslySetInnerHTML` can't get into the codebase.
- Vitest + Testing Library tests check that `<script>`, `<img src=x onerror=…>`, `[x](javascript:alert(1))` and `![x](https://evil.example/?q=secret)` all render as inert text.

---

## 10. Development Roadmap

Every phase ends with a **verification step and a pause for your review**. Phase 3 is large, so I suggest three review checkpoints inside it.

| Phase | Deliverables | Exit criteria (verified, not assumed) |
|-------|-------------|----------------------------------------|
| **1. Requirements & Architecture** | This document | ✅ Your approval |
| **2. Project Setup** | Monorepo (`backend/`, `frontend/`, `docs/`), `pom.xml` built on the 3 BOMs (§2.4), `maven-enforcer` (Java, Maven, `banDuplicateClasses`), the Swagger exclusion fix, Flyway V1 schema, config properties with validation, **startup embedding validation (L1/L2) and embedding-profile resolution**, Vite+React+TS+Tailwind skeleton, Dockerfiles, `docker-compose.yml`, `.env.example`, `.gitignore`, git init, `docs/*.md` from this plan | `mvn verify` passes with the enforcer; `mvn dependency:tree` shows no Jackson 2 in our code and no duplicate Swagger annotations; the app starts against Compose Postgres; `SELECT extversion FROM pg_extension WHERE extname='vector'` = 1.0.0, and `hnsw.iterative_scan` checked; the embedding probe passes; `/actuator/health` UP and non-allowlisted endpoints blocked; Swagger loads; `npm run build` passes |
| **3a. Auth** | Users, register/login/logout, JWT filter, security config, global exception handler, `/users/me` | Unit and integration tests green; manual curl flow shown |
| **3b. Documents + Pipeline** | Upload/list/detail/status/delete/reprocess, storage with compensating cleanup + **storage reconciler**, PDFBox extraction, cleaner, chunker, embeddings (profile, L3 checks), chunk persistence, **attempts, leases, heartbeats, fencing, recovery job** | Real PDF goes UPLOADED → COMPLETED with the correct chunk count and pages; failure paths tested (empty PDF, AI down); concurrency tests (#13, #13a) and storage tests (#19–#21) green; the backend is killed mid-processing and recovery is shown working |
| **3c. RAG + Chat** | Vector search (identity filter), prompt template with canary, **citation validator**, conversations, messages, dashboard, **evaluation corpus + 30-question dataset + `-Peval` runner + threshold sweep** | Real questions answered with correct page citations; off-topic question → "not found" with no LLM call; cross-user isolation tested; **first evaluation results recorded in `docs/rag-evaluation.md`** |
| **4. Frontend** | All 8 pages, auth flow, polling, chat UI, safe Markdown renderer, `reindexRequired` badge, Nginx CSP and security headers | Full manual walkthrough in the browser with **no CSP violations in the console**; headers checked with `curl -I`; rendering tests (#17) green; screenshots captured |
| **5. Testing** | Fill coverage gaps, security tests, prompt-injection suite (§9.1), `docs/testing-strategy.md` | Full test suite green; coverage report (JaCoCo) |
| **6. Final Review** | Code review pass, bug fixes, demo PDFs (the evaluation corpus), demo script, **final evaluation run** (metrics + average/P95 latency on your hardware), README, `docs/interview-preparation.md` | `docker compose up` from a clean clone works end-to-end; evaluation results documented as measured |

**Git workflow:** Conventional Commits (`feat(auth): ...`), at least one commit per sub-phase, so the history itself shows how the project progressed.

---

## 11. Risks & Mitigations

| Risk | Mitigation |
|------|-----------|
| Spring Boot 4 / Spring AI 2 are recent major lines, so there are fewer community examples | Versions pinned through the BOMs; property names checked against the 2.1.1 reference docs; integration tests cover every Spring AI touchpoint |
| Duplicate Swagger annotation classes (§2.4) | Exclusion + `banDuplicateClasses` enforcer rule |
| The strict citation policy causes false abstentions with small local models | Measured by the evaluation (false-abstention rate); prompt tuning first, a policy change only if the data supports it |
| Lease too short for slow hardware | Startup invariant check, configurable lease, and a `lease_lost` metric that shows it in practice |
| Local Node 22.14 is below what React Router 8 / jsdom 31 need | Pinned to compatible current versions (Q5) |
| The Ollama digest can't be read through Spring AI's client | Fallback: one plain `RestClient` call to `GET /api/tags`. If no digest is available, the revision is stored as NULL and a WARN is logged. |
| Orphan files pile up if deletions keep failing (e.g. permissions) | The reconciler retries on every run, and the `delete_failed` metric and WARN logs make it visible |
| The upload verifier can't see the original session in `pg_stat_activity` | The app uses a single DB role, which can see its own sessions; tests A2 and A4 confirm it. If visibility were ever missing, the outcome is *unknown* and the file is kept (the safe direction). |
| Cloud model names change or are retired | No defaults for cloud model names; startup fails clearly when one is missing |
| The `-Pgemini` build isn't covered by the default build | Test 22 is also run with `-Pgemini` in Phase 5, including the duplicate-class enforcer rule |
| CPU-only local LLM is slow or gives weaker answers | Small default model; switch to a free-tier cloud provider by config; benchmark in Phase 6 |
| Threshold too strict (misses answers) or too loose (unrelated context) | Tune with a labelled set of related and unrelated questions; configurable; scores logged at DEBUG |
| Testcontainers needs Docker running during `mvn verify` | Docker Desktop is installed. I'll confirm the tests can reach it in Phase 2 (there's a minor `~/.docker/config.json` permission warning to check). |
| Scanned PDFs | Detected and reported clearly as `FAILED`; OCR listed as future work |

---

## 13. Architectural Trade-offs (Revisions 2–4)

| Decision | Benefit | Cost / risk | Why it's acceptable |
|----------|---------|-------------|---------------------|
| Nimbus (`spring-security-oauth2-jose`) instead of jjwt | Version comes from the Spring Security BOM; no Jackson 2; algorithm pinning built in | API is more Spring-specific than jjwt's builder style | Same filter-based flow you approved. Easy to explain. |
| Lease columns on `documents`, no jobs table | No join, one row to lock, simple queries | No per-attempt history in the database | History is in logs and metrics. A jobs table can be added later without changing the API. |
| Progress-based heartbeat instead of a heartbeat thread | A stuck worker loses its lease instead of holding it forever | The lease must be longer than the slowest single step | Enforced by the startup invariant check |
| Bounded re-queue (3 attempts) before `FAILED` | A crash or redeploy doesn't force the user to retry by hand | A document that always crashes the worker is retried up to 3 times | Bounded, visible in metrics, then fails clearly |
| PK lookup on every request for `token_version` | Immediate logout and revocation | One indexed query per request | Microseconds at this scale; a cache is a documented upgrade path |
| Fail-fast embedding validation | Mismatched vectors can never be written or searched | The app won't start while the AI provider is down at boot | Compose ordering and the restart policy cover it; a loud failure beats silent corruption |
| Model-identity search filter | Removes silent garbage results after a model change | Documents can't be searched until reprocessed | Flagged in the API and UI with a one-click reprocess |
| Strict citation policy | Uncited (possibly invented) answers aren't shown | Possible false abstentions | Measured by the evaluation; Q7 lets you choose lenient |
| String matching + manual review instead of an LLM judge | Free, reproducible, no judge bias | Manual effort; 30 questions is a small sample, and P95 from 90 samples is a rough estimate | Stated openly in the results document; the dataset can grow |
| Strict CSP with no `'unsafe-inline'` | Strong XSS protection for the SPA | Swagger UI needs its own looser policy; the dev server is exempt | The exception only covers `/swagger-ui/**`, and Swagger can be switched off |
| React Router 7 / TypeScript 6 instead of the newest majors | Works with your local Node and the lint tooling today | Not the very latest majors | Both are current, maintained lines; an upgrade is a small change later |
| Exclude Spring AI's `swagger-annotations-jakarta` | No duplicate classes on the classpath | Spring AI's tool-calling schema generation might lose annotation hints | We don't use tool calling; the enforcer rule and tests guard it |
| Lease expiry checked in every worker write | Ownership depends only on time; a worker with an expired lease can't act, even before recovery runs | A worker that is merely slow (not dead) loses its work if it misses the lease | The startup invariant makes this rare, and the attempt is re-queued, not lost |
| `embedding_profiles` table (a sixth table) | Normalised identity, one null-safe FK comparison, switching back restores old documents | One extra table and a find-or-create at startup | Small, immutable reference data; easier to explain than eight repeated columns |
| Storage reconciler instead of a file-deletion queue table | One mechanism covers failed deletes, failed inserts, crashes and user cascades, with no extra table | A failed deletion can linger for up to one reconciler interval; no per-file attempt history | Orphans can't be reached through the API; metrics and logs show failures |
| Citation support measured, not enforced at runtime | No extra model or LLM call per answer | A correctly numbered citation can still misrepresent its source | Measured in the evaluation, snippets shown in the UI, limitation documented |
| Verify-before-delete for ambiguous commits | A document never loses its PDF because a commit confirmation was lost | One extra query when a commit fails; occasional *unknown* outcomes are left to the reconciler | Commit-phase failures are rare, and every uncertain path keeps the file, which is safe and recoverable |
| Reconciler collects all candidates before deleting, plus a mass-deletion guard | A DB outage or a wrong DB configuration can't trigger mass deletion | Orphans wait for a fully successful run; a real mass cleanup needs an operator | Orphans are harmless and unreachable, so safety matters more than speed |
| Gemini behind an opt-in Maven profile | The default build has no Google SDK dependencies | Two build variants; the Gemini variant needs its own test run | Only users who choose Gemini pay the dependency cost |
| Groq treated as chat-only | No assumptions about undocumented capabilities; clear startup error | Groq can't be the single provider for everything | Pair it with Ollama or OpenAI embeddings |
| NFC normalisation + a byte-based password limit | The same password always hashes the same; no 500s and no silent truncation | The character limit depends on the alphabet (e.g. 24 `€` signs) | The error message explains it, and it matches how BCrypt really works |

---

## Phase 2 Implementation Notes (24 Dec 2026)

Findings from building and verifying the project setup that refine the approved design:

| Topic | What we found | What we did |
|---|---|---|
| Jackson 2 on the classpath | Spring AI 2.1.1's OpenAI module uses the official `openai-java` SDK, which depends on Jackson 2.21.9. | Our code uses Jackson 3 only. The enforcer `bannedDependencies` rule fails the build if Jackson 2 (or jjwt) is declared directly. |
| Spring AI "decision" models | Spring AI 2.x auto-configures a decision model per provider, selected by `spring.ai.model.decision`. Left unset, the OpenAI one is created and fails without an API key. | `spring.ai.model.decision=none` in `application.properties`, next to the other selection defaults. |
| Replacing a Spring AI model in tests | The Ollama embedding auto-configuration's "missing bean" check only looks for its own type, so a test `EmbeddingModel` bean did not replace it. | Integration tests set `spring.ai.model.embedding=none` explicitly. |
| JVM time zone | On Windows with India Standard Time, Java reports `Asia/Calcutta`; the PostgreSQL 17 image rejects this legacy name when the JDBC driver sends it. | The application and the test JVMs run in UTC. All timestamps are `TIMESTAMPTZ`, so stored values are unaffected. |
| ESLint | ESLint 9 is end-of-life, and `eslint-plugin-react` does not support ESLint 10 yet. | ESLint 10; raw HTML (`dangerouslySetInnerHTML`) is banned with the built-in `no-restricted-syntax` rule. |
| Ollama model digest | Falling back to a NULL revision when the digest lookup fails would create a new embedding profile and wrongly flag documents for reindexing. | For Ollama the digest is required: transient failures are retried, and a model that isn't pulled fails startup. |
| pgvector 1.0 defaults | Measured on `pgvector/pgvector:1.0.0-pg17`: `hnsw.iterative_scan = strict_order`, `hnsw.ef_search = 40`. | Iterative HNSW scans are on by default, as the design assumed. |
| Windows paths | npm's `.cmd` shims break when the project path contains `&` (as in "Q&A"). Maven and Docker builds are unaffected. | Recommend a project path without special characters, outside OneDrive. |
