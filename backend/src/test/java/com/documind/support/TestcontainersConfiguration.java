package com.documind.support;

import com.documind.rag.ModelRevisionResolver;
import java.util.Optional;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared test infrastructure: a real PostgreSQL 17 + pgvector 1.0 container (same image as Docker Compose) and
 * offline replacements for the AI provider. Spring caches the context, so the container starts once per run.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    public static final String PGVECTOR_IMAGE = "pgvector/pgvector:1.0.0-pg17";
    public static final String FAKE_REVISION = "sha256:test-revision";

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer(DockerImageName.parse(PGVECTOR_IMAGE).asCompatibleSubstituteFor("postgres"));
    }

    /** Replaces the Ollama embedding model (its auto-configuration is switched off in AbstractIntegrationTest). */
    @Bean
    EmbeddingModel fakeEmbeddingModel() {
        return new FakeEmbeddingModel(768);
    }

    /** Replaces the Ollama chat model (its auto-configuration is switched off in AbstractIntegrationTest). */
    @Bean
    FakeChatModel fakeChatModel() {
        return new FakeChatModel();
    }

    /** Replaces the call to Ollama's /api/tags. */
    @Bean
    @Primary
    ModelRevisionResolver fakeModelRevisionResolver() {
        return (provider, model) -> "ollama".equals(provider) ? Optional.of(FAKE_REVISION) : Optional.empty();
    }
}
