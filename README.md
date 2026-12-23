# DocuMind AI – Intelligent Document Q&A System

Upload PDF documents and ask questions about them in natural language. DocuMind AI uses
Retrieval-Augmented Generation (RAG): it finds the relevant passages with vector similarity search
(PostgreSQL + pgvector) and asks an LLM to answer **only** from those passages, with page-level citations.

> **Project status:** Phase 2 (project setup) is complete: the build, database schema, startup checks,
> security baseline, frontend scaffold and Docker stack are in place. Features arrive in Phase 3
> (backend) and Phase 4 (frontend). The full README (screenshots, API guide, demo) is written in Phase 6.

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4.2.1, Spring Security 7, Spring Data JPA (Hibernate 7), Flyway, Bean Validation, Actuator |
| AI | Spring AI 2.1.1: Ollama (default for chat and embeddings), OpenAI, Groq (chat only), Google Gemini (opt-in `-Pgemini` build) |
| Database | PostgreSQL 17 + pgvector 1.0 (relational data and vectors in one database) |
| Documents | Apache PDFBox 3 |
| API docs | springdoc-openapi 3.2.1 (Swagger UI) |
| Frontend | React 19, TypeScript 6, Vite 8, Tailwind CSS 4, React Router 7, Axios |
| Tests | JUnit 6, Mockito, MockMvc, Testcontainers 2, Vitest |
| Infrastructure | Docker, Docker Compose, Nginx |

## Quick start (Docker)

Prerequisites: Docker Desktop with **at least 8 GB of memory** for the Docker VM (local LLM on CPU).

```bash
cp .env.example .env          # then set POSTGRES_PASSWORD (and JWT_SECRET from Phase 3a)
docker compose up -d --build
```

The first start downloads the Ollama models (~2.3 GB), so it can take several minutes.

| Service | URL |
|---|---|
| Frontend | http://localhost:3000 |
| Backend health | http://localhost:8080/actuator/health |
| Swagger UI | http://localhost:8080/swagger-ui.html |

## Local development

```bash
# Database and Ollama only
docker compose up -d postgres ollama ollama-init

# Backend (http://localhost:8080)
cd backend
mvn spring-boot:run           # set DB_PASSWORD to the value in .env

# Frontend (http://localhost:5173, proxies /api to :8080)
cd frontend
npm install
npm run dev
```

## Tests

```bash
cd backend && mvn verify      # unit + integration tests; integration tests need Docker running
cd frontend && npm test && npm run lint && npm run build
```

Automated tests never call a real AI provider: integration tests use a deterministic fake embedding model
and a real PostgreSQL + pgvector container.

## Documentation

- [Architecture](docs/architecture.md): requirements, decisions, security, AI providers, processing pipeline
- [RAG implementation](docs/rag-implementation.md): retrieval, prompts, citations, embedding profiles, evaluation
- [Database design](docs/database-design.md): ER diagram, schema, indexing strategy
- [API documentation](docs/api-documentation.md): endpoints and contracts
- [Testing strategy](docs/testing-strategy.md): test plan (completed in Phase 5)
- [Phase 1 design](docs/phase-1-design.md): the complete approved design document
