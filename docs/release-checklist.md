# DocuMind AI — Release Verification Checklist

> **Verified stack commit:** `0ab382e1fbc981defa351d1b21370eda1be99339` (`chore(release): sync docs, configure OpenAPI bearerAuth, and fix compiler warnings`)
> **Branch:** `main` (no Git remote configured; nothing pushed)
> **Verification date:** `2026-12-26`

This document records actual completed automated verification results separately from pending manual pre-release checks. Do not mark manual browser or deployment items complete until actually executed.

---

## 1. Completed Automated Production Stack Verification

### 1.1 Docker Stack Rebuild, Health & Volume Preservation

Rebuilt with `docker compose up -d --build` (no `down -v`, no volume removal, no database reset).

| Service / Container | Status / Health | Restarts | Image ID | Notes |
|---|---|---|---|---|
| `documind-backend-1` | `running` (`healthy`) | `0` | `sha256:156fa8f330e1ef2f165203cd7f660d6b9ece01b7b8c178836a7b1c977f829f3b` | Rebuilt from `0ab382e` (replaced stale image `60847aecd673` created `2026-12-24`). Size: `752MB`. |
| `documind-frontend-1` | `running` (no healthcheck) | `0` | `sha256:b58147082c759f0bc7da587e85f82d864ff0ffb400ffd5822c18d9d736bf5e68` | Unchanged `frontend/` source since Phase 4 CP5 (`2026-12-25T19:29:21Z`); `documind-frontend:latest` tag is `sha256:5959cafe70bf` (`103MB`, same build timestamp `2026-12-25T19:28:57Z`). |
| `documind-postgres-1` | `running` (`healthy`) | `0` | `sha256:5b07d56d9dff59b4dcfa6bb385f1870c9c4a2f30389bab4444e8d361e0739061` | `pgvector/pgvector:1.0.0-pg17` (PostgreSQL `17.12`). |
| `documind-ollama-1` | `running` (`healthy`) | `0` | `sha256:d77166071334b4e4f1047054cbf9492e444b2d34dcd4b4dea571ef3aeeed896d` | `ollama/ollama:0.40.25`. |
| `documind-ollama-init-1` | `Exited (0)` | `0` | `ollama/ollama:0.40.25` | Completed model check/pull cleanly. |

**Persistent named volumes verified intact:**

- `documind_postgres-data` → `documind-postgres-1:/var/lib/postgresql/data`
- `documind_ollama-models` → `documind-ollama-1:/root/.ollama` (`llama3.2:3b` and `nomic-embed-text:latest` confirmed via `GET http://localhost:11434/api/tags`)
- `documind_document-files` → `documind-backend-1:/data/documents`

Pre-rebuild PostgreSQL counts were all `0` (`users=0`, `documents=0`, `conversations=0`), so no `pg_dump` backup was required. All three named volumes were preserved.

---

### 1.2 Frontend & Nginx HTTP / CSP Verification (`http://localhost:3000`)

Verified with `curl.exe`:

| Endpoint | HTTP | Cache-Control | Result |
|---|---|---|---|
| `GET /` | `200` | `no-cache` | PASS — serves SPA shell (`626` bytes), same-origin assets only (`/favicon.svg`, `/assets/index-C6G-WHXv.js`, `/assets/index-BtwP36d3.css`). |
| `GET /chat` | `200` | `no-cache` | PASS — byte-for-byte identical SPA shell (`CHAT_SAME_AS_INDEX=True`). |
| `HEAD /assets/index-C6G-WHXv.js` | `200` | `public, max-age=31536000, immutable` | PASS — security headers present. |
| `HEAD /assets/index-BtwP36d3.css` | `200` | `public, max-age=31536000, immutable` | PASS — security headers present. |

Verified SPA response headers on `/`, `/chat`, and `/assets/*`:

- `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'`
  - Contains `script-src 'self'`, `style-src 'self'`, `img-src 'self' data:`, `object-src 'none'`, `base-uri 'self'`, `frame-ancestors 'none'`.
  - Contains **no** `unsafe-eval` and **no** `unsafe-inline`.
- `X-Content-Type-Options: nosniff`
- `X-Frame-Options: DENY`
- `Referrer-Policy: no-referrer`
- `Permissions-Policy: camera=(), microphone=(), geolocation=()`

---

### 1.3 Backend API, Actuator & Swagger Security Verification

Verified with `curl.exe` without printing environment variables or secrets:

| Endpoint | HTTP | Result |
|---|---|---|
| `GET http://localhost:8080/actuator/health` | `200` | PASS — returns `{"groups":["liveness","readiness"],"status":"UP"}` with no `components` leaked. |
| `GET http://localhost:8080/actuator/info` | `401` | PASS — `application/problem+json`, `errorCode: "AUTHENTICATION_REQUIRED"`. |
| `GET http://localhost:8080/actuator/env` | `401` | PASS — `application/problem+json`, `errorCode: "AUTHENTICATION_REQUIRED"`. |
| `GET http://localhost:8080/api/v1/documents` | `401` | PASS — `AUTHENTICATION_REQUIRED`, `X-Trace-Id`, `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Permissions-Policy: camera=(), microphone=(), geolocation=()`. |
| `GET http://localhost:3000/api/v1/documents` | `401` | PASS — proxied cleanly through Nginx with backend `ProblemDetail` JSON and `X-Trace-Id`. |
| `GET http://localhost:8080/swagger-ui/index.html` | `200` | PASS (`SWAGGER_ENABLED=true` effective in local stack) — `Content-Security-Policy: default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'`. |
| `GET http://localhost:8080/v3/api-docs` | `200` | PASS — `info.title = "DocuMind AI API"`, no top-level `security`, `bearerAuth` HTTP bearer JWT scheme present, `POST /api/v1/auth/register` and `POST /api/v1/auth/login` unauthenticated (no `security`), protected routes (`GET /api/v1/users/me`, `GET /api/v1/documents`, `POST /api/v1/conversations`) carry `security: [{"bearerAuth": []}]`. |

> **Note on `/api/` headers through Nginx:** `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'` applies to the API JSON response itself, **not** as a second CSP on the already-loaded SPA HTML document. Because `frontend/nginx/default.conf` includes `security-headers.conf` at `server {}` level and `location /api/` does not declare its own `add_header`, Nginx also appends the SPA security headers onto proxied `/api/` responses. That affects API responses only and does not weaken the SPA document policy.

---

### 1.4 Disposable-User 13-Step Functional Smoke Test (`http://localhost:3000/api/v1/`)

Executed against the live stack through the Nginx proxy using a unique disposable user (`release-smoke-cd90c5825360@example.com`, synthetic 2-page `1139`-byte PDF). No passwords, JWTs, API keys, or document/answer prose were printed.

| # | Step | HTTP | Result |
|---|---|---|---|
| 1 | `POST /api/v1/auth/register` | `201` | PASS (`role=USER`) |
| 2 | `POST /api/v1/auth/login` | `200` | PASS (`tokenType=Bearer`, `expiresIn=3600`) |
| 3 | `POST /api/v1/documents/upload` | `202` | PASS (`docStatus=UPLOADED`) |
| 4 | Poll `GET /api/v1/documents/{id}/status` | `200` | PASS (`polls=1`, `finalStatus=COMPLETED`) |
| 5 | `GET /api/v1/documents/{id}` | `200` | PASS (`pageCount=2`, `chunkCount=1`, `ollama/nomic-embed-text@sha256:0a109f422b47 (768d, doc-v1/query-v1)`) |
| 6 | `POST /api/v1/conversations` | `201` | PASS (scoped to uploaded document) |
| 7 | `POST /api/v1/conversations/{id}/messages` (grounded) | `201` | PASS |
| 8 | Grounded citation validation | — | PASS (`answerFound=True`, `sourceCount=1`, `matchingDocSources=1`, `[1]p1-2(0.799)`) |
| 9 | `POST /api/v1/conversations/{id}/messages` (unrelated) | `201` | PASS |
| 10 | Abstention verification | — | PASS (`answerFound=False`, `sourceCount=0`) |
| 11 | `DELETE /api/v1/documents/{id}` | `204` | PASS (post-commit physical file deletion succeeded on attempt `1`) |
| 12 | `POST /api/v1/auth/logout` | `204` | PASS |
| 13 | `GET /api/v1/users/me` with revoked JWT | `401` | PASS (`errorCode=TOKEN_REVOKED`) |

**Cleanup verified:**

- Exact row deletion executed: `DELETE FROM users WHERE id = '<uuid>'::uuid AND email = 'release-smoke-cd90c5825360@example.com';` → `DELETE 1`.
- Post-cleanup PostgreSQL counts: `users=0`, `documents=0`, `document_chunks=0`, `conversations=0`, `chat_messages=0`.
- Physical storage check (`find /data/documents`): `/data/documents/files` and `/data/documents/tmp` both empty.
- All temporary scratch files (PDF, JSON bodies, curl auth config, script) deleted.

---

### 1.5 Container Log Audit

- **`documind-backend-1`:** Active profiles `chat-ollama`, `embedding-ollama`. Flyway validated schema version `1` (`No migration necessary`). Embedding startup probe succeeded (`ollama/nomic-embed-text@sha256:0a109f422b47 (768d, doc-v1/query-v1)`). Lease and chat timeout validators passed (`lease=PT5M`, `maxSingleBatch=PT3M6S`, `minimumRequiredLease=PT4M1.2S`, `worstCaseRequestDuration=PT2M1S`). Started in `12.098s`. `AdminSeeder` logged `Admin seeding not configured`. Zero exceptions, zero stack traces, zero secret leaks, zero unexpected outbound calls. Harmless PDFBox fallback log (`Using fallback font LiberationSans for Helvetica`) occurred for the synthetic unembedded Helvetica test PDF.
- **`documind-frontend-1`:** All HTTP/proxy requests returned expected `200`/`201`/`202`/`204`/`401` statuses. Zero Nginx errors or upstream failures.
- **`documind-postgres-1`:** Healthy on PostgreSQL `17.12`. Zero errors during `2026-12-26` (earlier `2026-12-23`/`2026-12-24` diagnostic `SHOW` lines predate this rebuild).
- **`documind-ollama-1`:** `POST /api/chat` (`200`, `21.81s`) and `POST /api/embed` (`200`, `232.92ms`) succeeded with zero provider errors.

---

### 1.6 Live Chrome DevTools Check Status

- **Status:** **NOT RUN (`UNAVAILABLE`)** — Chrome remote debugging was not active (`DevToolsActivePort` not found at `%LOCALAPPDATA%\Google\Chrome\User Data\DevToolsActivePort`).
- No Chrome process was launched, and no Chrome user data, flags, or security settings were modified.
- HTTP header verification (Section 1.2) does **not** substitute for live browser execution. Complete Section 2.1 manually before public release.

---

## 2. Manual Pre-Release Verification Runbook (Pending)

### 2.1 Live Chrome DevTools CSP & UI Verification (`http://localhost:3000`)

1. Open a normal Chrome window and navigate to `http://localhost:3000`.
2. Open DevTools (`F12`), select **Console** (enable **Preserve log** and **Errors/Warnings**) and **Network** (enable **Preserve log**).
3. Verify initial load (`/`):
   - Zero `Content Security Policy` violation messages.
   - Zero uncaught JavaScript errors or failed asset loads.
   - Confirm in **Network** that every request goes to `http://localhost:3000` (zero third-party font/CDN/analytics/external requests).
4. Walk through core user flows while watching **Console** and **Network**:
   - Register a disposable account on `/register` (or log in on `/login`).
   - Open `/dashboard` and confirm stats render without runtime or CSP errors.
   - Upload a small PDF on `/documents`, watch polling transition to `COMPLETED`, and open `/documents/{id}`.
   - Open `/chat`, create a document-scoped conversation, and ask:
     - One grounded question → confirm Markdown renders safely, clickable citation chips appear, and clicking a citation opens the citation detail panel with matching page range and snippet.
     - One unrelated question → confirm abstention banner/copy renders with no citations.
   - Refresh the browser on `/chat` and confirm SPA routing works with zero CSP or 404 errors.
   - Open **Application → Storage** in DevTools:
     - Confirm `localStorage` contains **no** JWT.
     - Confirm `sessionStorage` stores the session entry while logged in and clears it after logout.
   - Change password in profile settings and confirm redirect to login with invalidated session, or click **Logout**.
   - Delete any test document and disposable account when done.
5. Record the date, browser version, and exact observed result here once complete.

### 2.2 Public / Production Deployment Pre-Flight

- [ ] Set `SWAGGER_ENABLED=false` (unless API docs are intentionally public behind access controls).
- [ ] Generate fresh cryptographically strong production `JWT_SECRET` (`openssl rand -base64 48`) and `POSTGRES_PASSWORD`.
- [ ] Terminate TLS at the reverse proxy/load balancer and configure HSTS (`Strict-Transport-Security`).
- [ ] Review `ADMIN_EMAIL` / `ADMIN_PASSWORD` policy; remove after initial seeding if not needed.
- [ ] Review whether `frontend/nginx/default.conf` should suppress duplicate SPA headers on `location /api/` (optional hardening; harmless today).
- [ ] Push to the user-approved Git remote and verify all three jobs in [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) (`backend-verify`, `backend-gemini`, `frontend-verify`) pass on hosted GitHub Actions.
- [ ] Verify end-to-end backup/restore of `documind_postgres-data` and `documind_document-files` before serving real users.

---

## 3. Related Documentation

- [Testing Strategy](./testing-strategy.md)
- [RAG Evaluation](./rag-evaluation.md)
- [API Documentation](./api-documentation.md)
- [Architecture](./architecture.md)
