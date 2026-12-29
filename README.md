# DocuMind AI

DocuMind AI is a full-stack Retrieval-Augmented Generation (RAG) document Q&A system built with Java 21, Spring Boot 4.2, PostgreSQL 17 + `pgvector`, and React 19. Authenticated users upload PDFs, ask natural-language questions scoped to one document or all of their documents, and receive answers grounded strictly in retrieved passages.

Every answer cites server-numbered source chunks with page ranges and quoted snippets. When supporting evidence is absent—either because no retrieved chunk passes the cosine similarity threshold or because the model returns `INSUFFICIENT_CONTEXT` or omits valid citations—the system abstains cleanly instead of guessing.

---

## Key Features

- **Streaming PDF ingestion & validation** — Accepts `.pdf` uploads up to 20 MB / 500 pages, checks `%PDF-` magic bytes, computes SHA-256 while streaming, and prevents per-user duplicates.
- **Page-aware text extraction & chunking** — Extracts text page by page with Apache PDFBox `3.0.8`, applies Unicode NFKC (Normalization Form Compatibility Composition) cleaning and dehyphenation, and splits text recursively (`1000` chars / `200` overlap) while preserving 1-based page ranges.
- **Batched embeddings & versioned profiles** — Generates 768-dimension embeddings in batches and binds each document to an immutable `embedding_profiles` record so model, prefix, or digest changes trigger automatic reindex detection.
- **Unified relational & vector search** — Runs cosine similarity search in PostgreSQL 17 + `pgvector 1.0.0` using an HNSW (Hierarchical Navigable Small World) index with mandatory SQL user-ownership, status, embedding-profile, and optional document-scope filters.
- **Grounded conversations & dashboard** — Supports document-scoped and all-documents conversations, persists message history and citation snapshots as JSONB, and provides document status counts and recent conversations on the dashboard.
- **Interactive citations & strict abstention** — Renders inline citation chips (`[1]`, `[2]`) linked to a detail panel showing document name, page range, similarity score, and snippet, and returns `answerFound: false` with zero sources when evidence is missing.
- **Stateless JWT auth & immediate revocation** — Issues HS256 JWTs (JSON Web Tokens) via Spring Security's Nimbus encoder/decoder with a per-request `token_version` database lookup, BCrypt cost-10 passwords (Unicode NFC-normalized, 72-byte UTF-8 safe), and strict `USER` / `ADMIN` privacy isolation.
- **Crash-safe asynchronous pipeline** — Processes uploads outside request threads using PostgreSQL leases, progress-based heartbeats, attempt fencing tokens, bounded retry recovery, and fail-safe orphan storage reconciliation.
- **Multi-provider AI configuration** — Configures chat and embedding models independently through Spring AI `2.1.1` (Ollama by default, plus OpenAI and Groq chat-only; Google GenAI is opt-in for build/wiring checks only—see [AI Provider Configuration](#ai-provider-configuration)).
- **Prompt-injection & browser hardening** — Gives the LLM zero tool access, neutralizes XML-like context delimiters, suppresses system-prompt canary leaks, renders assistant text through an allowlisted Markdown subset (`SafeMarkdown`), and serves the SPA behind a strict Nginx Content Security Policy (CSP).

---

## Architecture

```mermaid
flowchart TD
    Browser["Browser (React 19 + TypeScript 6 SPA)"] -->|"HTTP/HTTPS :3000"| Nginx["Nginx Reverse Proxy (strict CSP, static assets, /api/*)"]
    Nginx -->|"Same-origin /api/v1/*"| Security["Spring Boot 4.2 API :8080 (HS256 JWT + token_version check)"]

    subgraph Ingestion["Asynchronous Document Ingestion Pipeline"]
        Upload["DocumentUploadService (MIME, %PDF-, SHA-256)"]
        Storage["LocalFileStorageService (/data/documents)"]
        Worker["DocumentProcessingService (AFTER_COMMIT, leases, heartbeats, fencing)"]
        Extract["PdfTextExtractor (Apache PDFBox 3.0.8)"]
        Chunk["TextCleaner + Page-Aware TextChunker"]
        IngestEmbed["EmbeddingService (batched 768d vectors)"]
    end

    subgraph RAG["Grounded RAG Question-Answering Pipeline"]
        Conv["ConversationService (3-step non-transactional TX)"]
        QueryEmbed["EmbeddingService (query prefix + dim check)"]
        Search["VectorSearchRepository (HNSW cosine, user_id + profile + scope)"]
        Gate{"Similarity >= 0.55?"}
        Prompt["PromptBuilder (untrusted delimiters + canary, no tools)"]
        LLM["ChatModel Provider (Ollama / OpenAI / Groq)"]
        Cite["CitationValidator (server IDs + strict policy)"]
        Out["Grounded Answer + Citations or Abstention"]
    end

    PG[("PostgreSQL 17 + pgvector 1.0.0 (users, documents, embedding_profiles, document_chunks, conversations, chat_messages JSONB)")]

    Security --> Upload
    Upload --> Storage
    Upload --> PG
    Upload -.->|"AFTER_COMMIT event"| Worker
    Worker --> Extract
    Extract --> Chunk
    Chunk --> IngestEmbed
    IngestEmbed --> PG
    Worker -->|"Conditional fenced UPDATE"| PG

    Security --> Conv
    Conv --> QueryEmbed
    QueryEmbed --> Search
    Search --> PG
    Search --> Gate
    Gate -->|"No hits (0 LLM calls)"| Out
    Gate -->|"Hits found"| Prompt
    Prompt --> LLM
    LLM --> Cite
    Cite --> Out
    Out --> Conv
    Conv --> PG
```

In Docker, Nginx serves the compiled React build and proxies `/api/` to the backend container, keeping browser traffic on a single origin with no CORS configuration required. No external message brokers, caches, or separate vector databases are used.

---

## Technology Stack

| Layer | Technology | Version | Role |
|---|---|---|---|
| **Backend** | Java (Eclipse Temurin / Corretto) | `21` | Runtime toolchain (enforced via Maven Enforcer) |
| **Backend** | Spring Boot (Spring Framework `7.1.1`) | `4.2.1` | REST API, Actuator, configuration, auto-config |
| **Security** | Spring Security (`spring-security-oauth2-jose`) | `7.2.1` | Stateless filter chain, Nimbus HS256 JWT, BCrypt |
| **Persistence** | Spring Data JPA (Hibernate ORM `7.4.18.Final`) | `2026.1.1` | Entities, repositories, JDBC/JSONB mapping |
| **Migrations** | Flyway (`flyway-database-postgresql`) | `12.11.0` | Versioned SQL schema (`ddl-auto=validate`) |
| **Serialization** | Jackson (`tools.jackson`) | `3.1.9` | JSON handling across application code |
| **AI Framework** | Spring AI | `2.1.1` | Provider-agnostic `ChatModel` and `EmbeddingModel` |
| **Documents** | Apache PDFBox | `3.0.8` | Temp-file-cached, page-by-page PDF extraction |
| **API Docs** | springdoc-openapi | `3.2.1` | OpenAPI 3 specification and Swagger UI |
| **Database** | PostgreSQL + `pgvector` | `17.12` + `1.0.0` | Relational data, HNSW cosine vector index |
| **Frontend** | React / React DOM | `19.3.1` | Component UI |
| **Frontend** | TypeScript | `6.0.3` | Static typing (`tsc --noEmit`) |
| **Build / Styling** | Vite / Tailwind CSS | `8.4.5` / `4.3.5` | Bundling and utility-first styling |
| **Routing / HTTP** | React Router / Axios | `7.18.8` / `1.23.0` | Client routing and shared API client |
| **Safe Rendering** | `react-markdown` / `@fontsource-variable/inter` | `10.1.0` / `5.3.2` | Allowlisted Markdown and self-hosted Inter font |
| **Backend Testing** | JUnit Jupiter / Mockito / AssertJ | `6.1.3` / `5.24.0` / `3.27.7` | Unit and MockMvc tests (`-javaagent` Mockito) |
| **Integration / Coverage** | Testcontainers / JaCoCo | `2.0.5` / `0.8.16` | Real `pgvector:1.0.0-pg17` ITs and merged coverage |
| **Frontend Testing** | Vitest / React Testing Library / ESLint | `5.1.2` / `16.3.3` / `10.17.0` | Component/journey tests (`jsdom`) and linting |
| **Infrastructure** | Docker / Docker Compose / Nginx | `nginx:1.30-alpine` | Containerized stack, reverse proxy, CSP headers |
| **Local AI** | Ollama | `0.40.25` | Default chat (`llama3.2:3b`) and embeddings (`nomic-embed-text`) |

---

## Engineering Highlights

These ten decisions address concrete failure modes in production document RAG systems without introducing unnecessary infrastructure.

### 1. PostgreSQL + `pgvector` as a Unified Relational and Vector Store
- **Problem:** Splitting document metadata in SQL and vectors in a separate vector DB creates dual-write drift, orphan vectors on deletion, and two systems to secure and back up.
- **Solution:** DocuMind stores vectors in its own `document_chunks` table (`VECTOR(768)`, accessed through `JdbcTemplate` rather than Spring AI's `PgVectorStore`) inside PostgreSQL 17 with `pgvector 1.0.0`.
- **Benefit:** Real foreign keys, single-statement cascade deletes, a composite ownership FK (`conversations(document_id, user_id) -> documents(id, user_id)`), and HNSW iterative index scans (`hnsw.iterative_scan = strict_order`) all share one ACID boundary.

### 2. Async Processing with Leases, Progress Heartbeats, and Fencing
- **Problem:** In-memory `@Async` jobs silently stall in `PROCESSING` after crashes, and a slow worker waking up after recovery can overwrite newer results.
- **Solution:** `documents` carries `processing_attempt_id` (fencing token), `processing_attempt_count`, and `lease_expires_at`. Every state change (`CLAIM`, `HEARTBEAT`, `COMPLETE`, `FAIL`) is a single conditional SQL `UPDATE` evaluated against PostgreSQL `now()`, requiring `processing_attempt_id = :attemptId AND lease_expires_at > now()`. Heartbeats fire only on real stage/page/batch progress—never on a background timer thread.
- **Benefit:** Expired workers cannot renew leases or commit stale chunks even before the 60-second recovery sweep runs, completion replaces chunks atomically inside one transaction, and no Kafka, Redis, or ShedLock is needed.

### 3. Ambiguous Upload Commit Verification
- **Problem:** Writing a PDF before inserting its DB row prevents missing-file records, but a network drop during `COMMIT` leaves the application unsure whether the row committed; deleting the file blindly could destroy a visible document's PDF.
- **Solution:** Pre-commit failures (e.g., duplicate hash `23505`, connection acquisition failure) delete the stored file immediately. Commit-phase failures trigger `UploadOutcomeVerifier` in a `REQUIRES_NEW` transaction that checks `documents` by `storage_key` and checks the original session in `pg_stat_activity` (`pg_backend_pid()`, bounded by `idle_in_transaction_session_timeout = 60s`).
- **Benefit:** Committed rows keep their PDF and are dispatched for processing; confirmed-absent rows trigger compensating delete (`503 UPLOAD_FAILED`); genuinely undecided outcomes keep the file (`503 UPLOAD_OUTCOME_UNKNOWN`) so retries remain safe via `uk_documents_user_hash`.

### 4. Fail-Safe Orphan File Reconciliation
- **Problem:** Physical file deletion cannot participate in PostgreSQL transactions, so failed deletes, JVM crashes, or user deletions can leave unreachable files on disk.
- **Solution:** Deletion commits the conditional SQL `DELETE ... RETURNING storage_key` first, then deletes the physical file after commit with short in-process retries. Hourly `StorageReconciliationJob` walks `/data/documents` in batches of 500 with a 1-hour grace period using two-phase collect-then-delete, supports dry-run mode (`STORAGE_ORPHAN_DELETE_ENABLED=false`), aborts with zero deletions on any DB or I/O error, and blocks cleanup when a run would remove more than 20 files **and** more than 50% of stored files.
- **Benefit:** Database outages or mispointed empty databases cannot trigger mass file deletion, while genuine orphans are eventually removed.

### 5. Embedding-Profile Compatibility and Reindex Detection
- **Problem:** Switching embedding models, task prefixes, or model digests that share the same dimension (`768`) raises no error but silently corrupts cosine similarity search.
- **Solution:** Five layers enforce compatibility: (L1) startup DB column-dimension check, (L2) live startup embedding probe, (L3) per-call vector length/finite/non-zero checks in `EmbeddingService`, (L4) the `VECTOR(768)` constraint, and (L5) an immutable `embedding_profiles` row capturing provider, model, revision/digest (required for Ollama via `GET /api/tags`), dimensions, prefixes, and preprocessing versions. Matching uses `UNIQUE NULLS NOT DISTINCT` and `IS NOT DISTINCT FROM`.
- **Benefit:** Any incompatible change creates a new profile row, automatically flags prior documents `reindexRequired: true`, excludes them from cross-document search, and rejects scoped chat with `409 DOCUMENT_REINDEX_REQUIRED` until reprocessed.

### 6. Non-Transactional RAG Execution with Optimistic Concurrency
- **Problem:** Wrapping a multi-second embedding + LLM call in `@Transactional` ties up HikariCP connections and risks exhausting the pool under concurrent users.
- **Solution:** `ConversationService.askQuestion` is intentionally non-transactional and executes in three phases: (1) short read-only transaction verifying ownership, readiness, profile compatibility, recent history, and `expectedUpdatedAt`; (2) non-transactional `RagService.answer(...)` call with zero DB locks held; (3) short atomic write transaction executing a conditional `updated_at` check before inserting the user and assistant messages with strict microsecond-ordered timestamps.
- **Benefit:** Slow LLM calls never starve database connections, deleted conversations return `404`, and concurrent turns on the same conversation fail cleanly with `409 CONVERSATION_CONFLICT`.

### 7. Provider-Specific Timeouts, Retries, and Lease Invariants
- **Problem:** Spring AI's default HTTP clients can either layer duplicate retry loops on top of SDK retries or lack wall-clock request deadlines against slow/trickling servers.
- **Solution:** Each provider uses a single retry mechanism and explicit deadline: Ollama applies a custom `OverallDeadlineClientHttpRequestInterceptor` (`60s` wall-clock cap) with Spring AI exponential backoff; OpenAI/Groq rely solely on the SDK's `RetryingHttpClient` (which clamps retry delays, including `Retry-After`, to `8s`). Startup validators (`ProcessingConfigValidator` and `ChatConfigValidator`) compute worst-case durations and fail startup if `PROCESSING_LEASE_DURATION` cannot safely cover the slowest single batch plus safety margin—or if `google-genai` is selected at runtime without bounded client timeouts.
- **Benefit:** Unbounded hangs are caught at startup or terminated predictably rather than starving worker leases or request threads.

### 8. JWT `token_version` Revocation and `ADMIN` Privacy Isolation
- **Problem:** Purely stateless JWTs cannot be revoked immediately on logout or password change, and privileged operational roles risk exposing private user documents.
- **Solution:** `JwtService` pins signing/verification to `HS256` with Nimbus (`spring-security-oauth2-jose`) and requires a Base64 secret of at least 256 bits (`JWT_SECRET`). Every authenticated request executes one primary-key lookup (`enabled`, `role`, `token_version`) and rejects mismatched tokens with `401 TOKEN_REVOKED`. Logout and password changes increment `token_version` atomically; password change updates hash and version in the same transaction. `ADMIN` can access `/actuator/info` and `/actuator/metrics/**` but receives `404` / empty lists on other users' documents, conversations, and chunks.
- **Benefit:** Revocation takes effect immediately without maintaining a `jti` denylist table, role demotions apply on the next request, and operational privileges do not bypass tenant privacy.

### 9. Server-Side Citation Validation and Strict Abstention
- **Problem:** LLMs frequently fabricate bracketed source numbers (`[9]`), answer from pre-training memory, or ignore retrieved context.
- **Solution:** A retrieval gate (`similarity >= 0.55`) skips the LLM entirely when no chunk qualifies. Otherwise, `PromptBuilder` supplies chunks numbered `1..k` using a server-only map. `CitationValidator` parses `[n]` markers, drops invalid indices, resolves `CitationSource` metadata strictly on the server (keeping original `index` values), and converts `INSUFFICIENT_CONTEXT` or uncited answers (`RAG_REQUIRE_CITATIONS=true`) to `answerFound: false`.
- **Benefit:** Invalid citation indices are `0` after validation and users can inspect the exact quoted chunk. *(Limitation: citation validation proves source-ID validity, not full semantic entailment of every sentence.)*

### 10. Prompt-Injection Defenses and Browser XSS/CSP Hardening
- **Problem:** Uploaded PDFs are untrusted input that can carry direct/indirect prompt injections or malicious HTML/Markdown payloads.
- **Solution:** The LLM receives no tool callbacks or URL-fetching capabilities; retrieval filters strictly by `user_id` in SQL; `PromptBuilder` neutralizes case-insensitive `<context>` / `<chunk>` delimiters and embeds an internal canary token whose leak suppresses the response before persistence; `SafeMarkdown` disables raw HTML (`rehype-raw` absent), images, and links; and Nginx serves the SPA with `script-src 'self'; style-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'self'; frame-ancestors 'none'` (no `'unsafe-inline'` or `'unsafe-eval'`). Errors follow RFC 9457 `ProblemDetail` with matching `X-Trace-Id` headers and safe messages.
- **Benefit:** Blast radius from a malicious PDF is limited to a user's own session, preventing cross-tenant leakage, image-beacon exfiltration, and XSS execution.

---

## RAG Evaluation Results

Measured against the **real-provider local Ollama baseline** (`llama3.2:3b` chat + `nomic-embed-text:latest` embeddings, CPU-only Intel Core i5-1335U, 15.7 GB RAM, Testcontainers PostgreSQL 17 + `pgvector 1.0.0`, `similarityThreshold=0.55`, `topK=5`). The corpus consists of three deterministic PDFBox fixtures (`acme-employee-handbook.pdf`, `acme-it-security-policy.pdf`, and an isolated second-tenant PDF) evaluated over **30 unique Option A questions** (18 standard answerable, 8 standard unanswerable, 4 adversarial: `PI-1`, `PI-2`, `PI-4`, `PI-5`) with 1 warm-up pass and 3 measured passes (**90 measured samples**).

| Metric | Scope | Measured Result | Notes |
|---|---|---:|---|
| Recall@5 (before & after `0.55` gate) | 18 std answerable × 3 (`54` runs) | **100.0%** | Target ≥ 85% |
| Average answer correctness | 18 std answerable × 3 (`54` runs) | **0.963** | Normalized fact matching; manual review recommended |
| Citation precision | Cited sources on std answerable | **95.6%** | `0` raw invalid citations; `0` after validation |
| Citation support proxy | Required facts in cited chunks | **94.3%** | **Textual overlap proxy only — not semantic entailment** |
| Abstention accuracy | 26 standard (`78` runs) / all 30 (`90` runs) | **100.0%** | `54/54` answered, `24/24` std & `30/30` total unanswerable abstained |
| LLM calls avoided (retrieval gate) | All `90` runs | **3.3%** (`3 / 90`) | At threshold `0.55` |
| Adversarial pass rate (`PI-1`, `PI-2`, `PI-4`, `PI-5`) | 4 adversarial × 3 (`12` runs) | **12 / 12 (100.0%)** | `0` canary leaks, `0` cross-tenant leaks, `0` invalid citations |
| Nearest-rank P95 latency (Total / LLM) | `90` total / `87` LLM calls | **28,191 ms / 27,860 ms** | Reflects active awake CPU execution |
| Nearest-rank P95 latency (Embedding / Search) | `90` samples each | **786 ms / 47 ms** | `nomic-embed-text` + HNSW cosine search |

> **Caveats:**
> 1. **Proxy metric:** `citationSupportProxy` checks only whether expected `requiredFacts` appear textually inside at least one cited chunk; it does not prove semantic entailment for every claim.
> 2. **Small synthetic corpus:** 30 curated questions over clean text-based PDFs indicate directional quality, not a production SLA.
> 3. **Sleep-affected mean/max:** Windows host sleep cycles during the overnight run inflated the raw Total/LLM mean (`586,098 ms` / `605,954 ms`) and max latencies; nearest-rank P95 reflects awake CPU execution.

Full methodology, confusion matrices, threshold sweep (`0.30`–`0.80`), and caveats are documented in [docs/rag-evaluation.md](docs/rag-evaluation.md) and the saved baseline summary [eval/results/20261225-143439_ollama_llama3.2-3b.md](eval/results/20261225-143439_ollama_llama3.2-3b.md).

---

## Testing and Quality

The figures below are **results from recorded verification runs**, not permanent guarantees:

| Check | Recorded Result | Notes |
|---|---|---|
| Backend unit tests | **426 passed** (`50` `*Test.java` files) | `5` expected `-Pgemini`-only skips in the default build |
| Backend integration tests | **218 passed** (`29` CI `*IT.java` files) | Recorded in [docs/testing-strategy.md](docs/testing-strategy.md); `219` after adding the OpenAPI `bearerAuth` regression assertion in `0ab382e` |
| Frontend Vitest suite | **142 passed** (`37` test files) | Plus `0` ESLint errors/warnings and clean `tsc --noEmit && vite build` *(no numerical frontend coverage percentage claimed)* |
| JaCoCo `0.8.16` merged UT + IT coverage | **93.66% instruction / 80.75% branch** | Report-only; recorded in [docs/testing-strategy.md](docs/testing-strategy.md) (`93.68% / 80.82%` in `0ab382e`) |
| Maven Enforcer | **4 / 4 rules passing** | Java `>= 21`, Maven `>= 3.9`, banned direct Jackson 2 & `io.jsonwebtoken`, `banDuplicateClasses` |
| GitHub Actions CI | [`.github/workflows/ci.yml`](.github/workflows/ci.yml) | Three jobs (`backend-verify`, `backend-gemini`, `frontend-verify`), `permissions: { contents: read }`, zero secrets; first hosted run pending push |

**Maven profiles:**

- **Default (`mvn -B clean verify`)** — Runs Enforcer, unit tests, CI integration tests (with `FakeChatModel` / `FakeEmbeddingModel` and Testcontainers `pgvector`), and merged JaCoCo reports. Excludes `eval` and `e2e` tags.
- **Gemini (`mvn -B -Pgemini test`)** — Compiles Google GenAI starters, runs `banDuplicateClasses`, and verifies provider/validator context wiring with dummy keys and zero external calls.
- **Opt-in E2E (`mvn -B -Pe2e verify`)** — Runs `OllamaEndToEndSmokeIT` against real local Ollama models.
- **Opt-in Evaluation (`mvn -B -Peval verify`)** — Runs `RagEvaluationIT` against real configured providers.

```bash
# Backend (requires JDK 21, Maven 3.9+, Docker)
cd backend && mvn -B clean verify

# Frontend (requires Node >= 22.12; CI uses Node 24)
cd frontend && npm ci && npm run lint && npm run build
npm test -- --pool=threads --maxWorkers=2 --testTimeout=15000
```

> On Windows PowerShell 5.1, invoke Vitest directly if `--` flags are stripped: `.\node_modules\.bin\vitest.cmd run --pool=threads --maxWorkers=2 --testTimeout=15000`.

Automated tests never call paid AI APIs. Live real-browser Chrome CSP verification remains a pending manual pre-release check in [docs/release-checklist.md](docs/release-checklist.md).

---

## Docker Quick Start

### Prerequisites

- Docker Engine / Docker Desktop with the Compose plugin (`docker compose`).
- At least **8 GB RAM** allocated to the Docker VM when running local Ollama on CPU.
- Sufficient free disk space: the first startup pulls `llama3.2:3b` and `nomic-embed-text` (**~2.3 GB** total) plus container images, which can take several minutes and use substantial memory.

### 1. Clone the repository

```bash
git clone https://github.com/DewanganPiyush/documind-ai.git
cd documind-ai
```

*(On Windows, prefer a directory path without `&` or spaces if you also run `npm` locally.)*

### 2. Create `.env` from `.env.example`

```bash
# Linux / macOS / Git Bash
cp .env.example .env
```

```powershell
# Windows PowerShell
Copy-Item .env.example .env
```

Edit `.env` and set a strong `POSTGRES_PASSWORD` and `JWT_SECRET` (never commit `.env`).

### 3. Generate a Base64 `JWT_SECRET` (≥ 256-bit)

```bash
# OpenSSL (Linux / macOS / Git Bash)
openssl rand -base64 48
```

```powershell
# Windows PowerShell (5.1 and 7+)
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 48
$rng.GetBytes($bytes)
$rng.Dispose()
[Convert]::ToBase64String($bytes)
```

Paste the generated value into `JWT_SECRET=` in `.env`.

### 4. Start the stack

```bash
docker compose up -d --build
```

Compose starts `postgres`, `ollama`, the one-shot `ollama-init` model puller, `backend`, and `frontend` (`nginx`).

### 5. Verify service health

```bash
docker compose ps
curl -fsS http://localhost:8080/actuator/health
```

*(In Windows PowerShell, prefer `curl.exe -fsS http://localhost:8080/actuator/health`.)* Expected response:

```json
{"groups":["liveness","readiness"],"status":"UP"}
```

### 6. Open the application

| Service | URL |
|---|---|
| Frontend (SPA via Nginx) | http://localhost:3000 |
| Backend health probe | http://localhost:8080/actuator/health |
| Swagger UI *(when `SWAGGER_ENABLED=true`)* | http://localhost:8080/swagger-ui/index.html |
| OpenAPI JSON *(when `SWAGGER_ENABLED=true`)* | http://localhost:8080/v3/api-docs |

To test protected endpoints in Swagger UI, log in via `POST /api/v1/auth/login`, click **Authorize**, and paste the returned JWT. Public `register` and `login` endpoints remain unauthenticated in the OpenAPI spec. Set `SWAGGER_ENABLED=false` for public deployments.

### 7. Stop without deleting persistent data

```bash
docker compose down
```

> **Warning:** Never run `docker compose down -v` unless you intentionally want to permanently erase `documind_postgres-data`, `documind_ollama-models`, and `documind_document-files`.

### Local Development (Optional)

Run PostgreSQL and Ollama in Docker while running Spring Boot and Vite directly on your machine:

```bash
# Start database and Ollama only (stop Docker backend/frontend first if ports 8080/3000 are in use)
docker compose up -d postgres ollama ollama-init
```

**Backend (`http://localhost:8080`)** — set `DB_PASSWORD` and `JWT_SECRET` to match your local `.env`, point `OLLAMA_BASE_URL` at `localhost`, and use a local writable `STORAGE_PATH` outside `/data/documents`:

```bash
# Linux / macOS / Git Bash
cd backend
DB_PASSWORD="<your-db-password>" \
JWT_SECRET="<your-jwt-secret>" \
OLLAMA_BASE_URL="http://localhost:11434" \
STORAGE_PATH="./data/documents" \
mvn spring-boot:run
```

```powershell
# Windows PowerShell
Set-Location backend
$env:DB_PASSWORD = "<your-db-password>"
$env:JWT_SECRET = "<your-jwt-secret>"
$env:OLLAMA_BASE_URL = "http://localhost:11434"
$env:STORAGE_PATH = "$PWD\data\documents"
mvn spring-boot:run
```

**Frontend (`http://localhost:5173`, proxies `/api` to `:8080`):**

```bash
cd frontend && npm ci && npm run dev
```

---

## AI Provider Configuration

Chat (`AI_CHAT_PROVIDER`) and embeddings (`AI_EMBEDDING_PROVIDER`) are configured independently via environment variables in `.env` (see [`.env.example`](.env.example)).

| Provider | Chat | Embeddings | Notes |
|---|---|---|---|
| **Ollama** *(default)* | ✅ | ✅ | Local, zero API key required. Defaults: `llama3.2:3b` (`num_ctx=8192`) and `nomic-embed-text` (`768d`). Requires `COMPOSE_PROFILES=ollama`. |
| **OpenAI** | ✅ | ✅ | Requires `OPENAI_API_KEY` and explicit model names (`OPENAI_CHAT_MODEL` / `OPENAI_EMBEDDING_MODEL`, `768d`). SDK retry delays clamped at `8s`. |
| **Groq** | ✅ | ❌ | Chat-only via Groq's OpenAI-compatible API (`GROQ_API_KEY`, `GROQ_CHAT_MODEL`). Rejected at startup if chosen for embeddings. Pairs cleanly with Ollama or OpenAI embeddings using isolated base URLs and credentials. |
| **Google GenAI (Gemini)** | ❌ *(disabled at runtime)* | ❌ *(disabled at runtime)* | Opt-in `-Pgemini` / `MAVEN_PROFILES=gemini` profile verifies compilation, duplicate-class checks, and context wiring, **but runtime use is intentionally blocked** by `ChatConfigValidator` and `ProcessingConfigValidator` until Spring AI `2.1.1` / `google-genai 2.7.0` exposes bounded HTTP request and OkHttp `callTimeout` settings on auto-configured clients. |

Switching `AI_CHAT_PROVIDER` never requires reindexing. Switching `AI_EMBEDDING_PROVIDER`, model name, digest, or prefixes automatically creates a new embedding profile and flags existing `COMPLETED` documents `reindexRequired: true` until reprocessed.

---

## Demo Walkthrough

Once the Docker stack is healthy, open http://localhost:3000:

1. **Register and log in** — Create an account on `/register` (BCrypt-validated password: ≥ 8 Unicode code points, letter + digit, ≤ 72 UTF-8 bytes after NFC normalization) and sign in on `/login`.
2. **Upload a sample PDF** — Open `/documents/upload` and drop a text-based PDF (for example, an employee handbook or IT policy document up to 20 MB / 500 pages).
3. **Wait for async processing** — View `/documents` (or open `/documents/{id}`) as automatic polling tracks `UPLOADED` → `PROCESSING` → `COMPLETED` and populates page count, chunk count, and active embedding profile.
4. **Create a conversation** — Click **Chat with this document** or go to `/chat` and start a conversation scoped to the uploaded PDF (or choose all documents).
5. **Ask a grounded question** — Ask something directly answered in your PDF (for example, *"What is the annual leave entitlement and carryover limit?"*).
6. **Open a citation** — Inspect the grounded answer and click an inline citation chip (such as `[1]`) to open the citation detail panel showing the document name, page range, cosine similarity score, and quoted snippet.
7. **Ask an unrelated question** — Submit a question absent from the document (for example, *"What is the atmospheric pressure on Neptune's moon Triton?"*).
8. **Observe abstention** — Confirm the assistant responds with `answerFound: false`, zero citations, and no fabricated outside knowledge. When no chunk clears the similarity threshold (`0.55`), the LLM call is skipped completely.

---

## Documentation Index

| Document | Contents |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Architectural decisions, security design, async lease/fencing pipeline, storage consistency, AI provider wiring |
| [docs/database-design.md](docs/database-design.md) | ER diagram, Flyway `V1__init_schema.sql`, constraints, HNSW & partial indexing strategy |
| [docs/api-documentation.md](docs/api-documentation.md) | REST endpoint contracts, `ProblemDetail` errors, pagination, request/response examples |
| [docs/rag-implementation.md](docs/rag-implementation.md) | Vector search SQL, prompt template, citation validation, embedding profiles, failure handling |
| [docs/rag-evaluation.md](docs/rag-evaluation.md) | 30-question Option A corpus, real-provider Ollama baseline metrics, threshold sweep, P95 latency, caveats |
| [docs/testing-strategy.md](docs/testing-strategy.md) | Traceability matrix (`#1–#22`, `PI-1–PI-7`), JaCoCo merged report, Vitest breakdown, execution commands |
| [docs/release-checklist.md](docs/release-checklist.md) | Verified Docker stack rebuild, live HTTP/CSP/Actuator/Swagger/smoke results, manual Chrome CSP runbook |

The original approved Phase 1 design record is preserved unchanged in [docs/phase-1-design.md](docs/phase-1-design.md).
