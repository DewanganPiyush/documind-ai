# DocuMind AI - API Documentation

> Approved on 24 Dec 2026 (Phase 1, revision 5). Open questions Q1-Q7 were resolved with the recommended defaults; springdoc 3.2.1 was selected.
> Section numbers such as §4.6 refer to the approved Phase 1 design, preserved unchanged in [phase-1-design.md](phase-1-design.md).

## 6. REST API Contracts

### 6.1 Conventions

- Base path `/api/v1`, JSON, `Authorization: Bearer <token>` everywhere except `/auth/register`, `/auth/login`, `/actuator/health` and Swagger.
- **Success:** the resource DTO directly, or `PageResponse<T>`. **Errors:** always `ProblemDetail`.
- **Pagination:** `?page=0&size=20&sort=createdAt,desc`. Size is capped at 100, and sort fields are whitelisted.
- Swagger UI at `/swagger-ui.html`, OpenAPI JSON at `/v3/api-docs`, with a JWT "Authorize" button.

```json
// PageResponse<T>
{ "content": [ ... ], "page": 0, "size": 20, "totalElements": 42, "totalPages": 3, "last": false }

// ProblemDetail (all errors)
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Request validation failed",
  "instance": "/api/v1/auth/register",
  "errorCode": "VALIDATION_FAILED",
  "timestamp": "2026-12-23T17:10:00Z",
  "traceId": "8f2c1a9e4b7d",
  "fieldErrors": [ { "field": "email", "message": "must be a well-formed email address" } ]
}
```

### 6.2 Endpoint Summary

| Method | Path | Auth | Success | Main errors |
|--------|------|------|---------|-------------|
| POST | `/auth/register` | Public | 201 | 400, 409 `EMAIL_ALREADY_EXISTS` |
| POST | `/auth/login` | Public | 200 | 400, 401 `INVALID_CREDENTIALS` |
| POST | `/auth/logout` | User | 204 | 401 |
| GET | `/users/me` | User | 200 | 401 |
| PUT | `/users/me/password` | User | 204 | 400, 401, 422 `CURRENT_PASSWORD_INCORRECT` |
| POST | `/documents/upload` | User | **202** + `Location` | 400 `INVALID_FILE`, 409 `DUPLICATE_DOCUMENT`, 413 `FILE_TOO_LARGE`, 503 `UPLOAD_FAILED` / `UPLOAD_OUTCOME_UNKNOWN` (§3.6.1) |
| GET | `/documents` | User | 200 (paged, `?status=`) | 400 |
| GET | `/documents/{id}` | User | 200 | 404 |
| GET | `/documents/{id}/status` | User | 200 | 404 |
| POST | `/documents/{id}/reprocess` | User | 202 | 404, 409 `INVALID_DOCUMENT_STATE` |
| DELETE | `/documents/{id}` | User | 204 | 404, 409 `DOCUMENT_BUSY` (while PROCESSING) |
| POST | `/conversations` | User | 201 + `Location` | 400, 404 (document), 409 `DOCUMENT_NOT_READY` / `DOCUMENT_REINDEX_REQUIRED` |
| GET | `/conversations` | User | 200 (paged) | — |
| GET | `/conversations/{id}` | User | 200 | 404 |
| GET | `/conversations/{id}/messages` | User | 200 (paged, chronological) | 404 |
| POST | `/conversations/{id}/messages` | User | 201 | 400, 404, 409 `DOCUMENT_NOT_READY` / `DOCUMENT_REINDEX_REQUIRED` / `CONVERSATION_CONFLICT`, 503 `AI_PROVIDER_UNAVAILABLE`, 504 `AI_PROVIDER_TIMEOUT` |
| DELETE | `/conversations/{id}` | User | 204 | 404 |
| GET | `/dashboard/summary` | User | 200 | — |
| GET | `/actuator/health` | Public | 200 | — |
| GET | `/actuator/metrics`, `/info` | ADMIN | 200 | 401, 403 |

*Added beyond your list (each is small and needed by the UI):* `logout`, `users/me`, `users/me/password` (Profile page), `documents/{id}/reprocess` (recover from `FAILED`), `GET conversations/{id}` (chat header).

**Changes since revision 1.** All additive; no existing field or endpoint changes meaning.
- `POST /documents/upload`: new `503 UPLOAD_FAILED` (safe to retry) and `503 UPLOAD_OUTCOME_UNKNOWN` (check the documents list; a retry is still safe because of the duplicate check).
- `DocumentSummary` / `DocumentDetail`: new `reindexRequired` (boolean). `DocumentDetail` also gets `processingAttempts` (int). `embeddingModel` is now a readable label for the document's embedding profile, e.g. `ollama/nomic-embed-text@sha256:<digest> (768d, doc-v1/query-v1)`.
- `POST /documents/{id}/reprocess`: allowed for `FAILED`, **or** for `COMPLETED` with `reindexRequired=true`.
- `POST /conversations`: rejects documents with `reindexRequired=true` using `409 DOCUMENT_REINDEX_REQUIRED`.
- `POST /conversations/{id}/messages`: new `409 DOCUMENT_REINDEX_REQUIRED` and `409 CONVERSATION_CONFLICT` (concurrent message submission). `sources` now lists only the chunks the answer validly cited, each keeping its original `index`.
- Actuator: `/actuator/health/liveness` and `/readiness` are public. Any other `/actuator/**` path not in the table is denied.

### 6.3 Request / Response Examples

**POST `/auth/register`** → `201`
```json
// request
{ "fullName": "Piyush Dewangan", "email": "piyush@example.com", "password": "Str0ngPass!" }
// response
{ "id": "7b1e...", "fullName": "Piyush Dewangan", "email": "piyush@example.com", "role": "USER", "createdAt": "2026-12-23T17:10:00Z" }
```
Validation: name 2–100 chars, valid email, and a password that meets **all** of these rules:
- **At least 8 characters** (counted as Unicode code points), including at least one letter and one digit.
- **At most 72 bytes in UTF-8**, which isn't the same as 72 characters. BCrypt only processes the first 72 bytes, and Spring Security's `BCryptPasswordEncoder` throws an error for longer input rather than truncating it silently. ASCII characters take 1 byte, `é` takes 2, `€` takes 3 and most emoji take 4. So `a1b` + 23 × `€` (26 characters, 72 bytes) is accepted, but adding one more ASCII character (27 characters, 73 bytes) is rejected. The letter and digit rules still apply: a password made only of `€` signs or emoji is rejected however short it is.
- The password is **normalised to Unicode NFC first**, at registration and at login, so the same password typed on different keyboards or operating systems produces the same bytes and the same hash. The byte limit is checked on the normalised form.
- A custom Bean Validation constraint, `@BcryptSafePassword`, enforces these rules and returns a clear field error (`400 VALIDATION_FAILED`): "Password must be at most 72 bytes in UTF-8 (fewer characters if it contains accented letters or emoji)". The encoder never receives invalid input, so it can't cause a 500.
- The same rules apply to the new password in `PUT /users/me/password`, and the new password must differ from the current one (compared after NFC normalisation; otherwise `400 VALIDATION_FAILED` on `newPassword`). At login, an over-long password gets the generic `401 INVALID_CREDENTIALS` without ever reaching the encoder.
- The frontend mirrors the byte check with `new TextEncoder().encode(password.normalize('NFC')).length`. That's only for user experience; the server decides.

**POST `/auth/login`** → `200`
```json
{ "accessToken": "eyJhbGciOi...", "tokenType": "Bearer", "expiresIn": 3600,
  "user": { "id": "7b1e...", "fullName": "Piyush Dewangan", "email": "piyush@example.com", "role": "USER" } }
```
The same `401 INVALID_CREDENTIALS` is returned for a wrong email and a wrong password, so attackers can't find out which emails are registered.

**POST `/documents/upload`** (multipart field `file`) → `202 Accepted`
```json
{ "id": "c4d2...", "originalFilename": "employee-policy.pdf", "sizeBytes": 1834221,
  "status": "UPLOADED", "createdAt": "2026-12-23T17:12:00Z" }
```
`409 DUPLICATE_DOCUMENT` includes `"existingDocumentId"` in the ProblemDetail so the UI can link to it.

**GET `/documents/{id}`** → `200`
```json
{ "id": "c4d2...", "originalFilename": "employee-policy.pdf", "sizeBytes": 1834221,
  "status": "COMPLETED", "pageCount": 100, "chunkCount": 312, "embeddingModel": "ollama/nomic-embed-text@sha256:<digest> (768d, doc-v1/query-v1)",
  "reindexRequired": false, "processingAttempts": 1,
  "failureReason": null, "processingStartedAt": "...", "processingCompletedAt": "...",
  "createdAt": "...", "updatedAt": "..." }
```

**GET `/documents/{id}/status`** → `200` (lightweight, for polling)
```json
{ "id": "c4d2...", "status": "PROCESSING", "failureReason": null, "updatedAt": "..." }
```

**POST `/conversations`** → `201`
```json
// request (both optional; documentId omitted = search all my documents)
{ "title": "Leave policy questions", "documentId": "c4d2..." }
// response
{ "id": "a91f...", "title": "Leave policy questions", "documentId": "c4d2...",
  "documentName": "employee-policy.pdf", "createdAt": "...", "updatedAt": "..." }
```
If no title is given, it's set from the first question (trimmed to 60 chars).

**POST `/conversations/{id}/messages`** → `201`
```json
// request
{ "question": "What is the company's annual leave policy?" }
// response
{
  "userMessage": { "id": "m1...", "role": "USER", "content": "What is the company's annual leave policy?", "createdAt": "..." },
  "assistantMessage": {
    "id": "m2...", "role": "ASSISTANT",
    "content": "Full-time employees receive 24 days of paid annual leave per year, accrued monthly [1]. Up to 5 unused days can be carried forward [2].",
    "answerFound": true,
    "sources": [
      { "index": 1, "documentId": "c4d2...", "documentName": "employee-policy.pdf",
        "pageStart": 14, "pageEnd": 14, "similarity": 0.82, "snippet": "Annual Leave: All full-time employees..." },
      { "index": 2, "documentId": "c4d2...", "documentName": "employee-policy.pdf",
        "pageStart": 15, "pageEnd": 16, "similarity": 0.74, "snippet": "Carry Forward: A maximum of five (5)..." }
    ],
    "createdAt": "..."
  }
}
```
*(Illustrative values only. Real answers come from the LLM.)* When nothing relevant is found: `"answerFound": false`, a clear message, and `"sources": []`.

**GET `/dashboard/summary`** → `200`
```json
{ "totalDocuments": 12, "completedDocuments": 9, "processingDocuments": 2, "failedDocuments": 1,
  "totalConversations": 7,
  "recentConversations": [ { "id": "a91f...", "title": "Leave policy questions", "documentId": "c4d2...", "documentName": "employee-policy.pdf", "updatedAt": "..." } ] }
```
`processingDocuments` counts both `UPLOADED` and `PROCESSING`.
